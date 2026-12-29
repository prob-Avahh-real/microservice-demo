package com.demo.inventory.service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import com.demo.common.DeductionView;
import com.demo.common.DeductResult;
import com.demo.common.ErrorCodes;
import com.demo.common.InventoryView;
import com.demo.common.RestoreResult;
import com.demo.inventory.config.SeedData;
import com.demo.inventory.domain.DeductionRecord;
import com.demo.inventory.domain.DeductionRepository;
import com.demo.inventory.domain.InventoryItem;
import com.demo.inventory.domain.InventoryRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * 库存领域逻辑。
 *
 * <p>注意「库存不足」与「上游不可用」是两件事：前者是业务拒绝（返回 {@code success=false}），
 * 后者由调用方的熔断器处理。这里从不把业务拒绝伪装成异常，也从不把失败涂成成功。
 *
 * <p>扣减与补偿都以 {@code deductionId} 为幂等键：同一把键重试只会产生一次库存变化。
 */
@Service
public class DefaultInventoryService implements InventoryService {

    private static final Logger log = LoggerFactory.getLogger(DefaultInventoryService.class);

    private final InventoryRepository repository;
    private final DeductionRepository deductions;
    private final MeterRegistry meterRegistry;

    /** 兜底 999 = 永不告警；真实阈值由 config-server 下发（5）。 */
    @Value("${demo.inventory.low-stock-threshold:999}")
    private int lowStockThreshold;

    @Value("${demo.inventory.max-deduct-per-request:1000}")
    private int maxDeductPerRequest;

    public DefaultInventoryService(InventoryRepository repository,
                                   DeductionRepository deductions,
                                   MeterRegistry meterRegistry) {
        this.repository = repository;
        this.deductions = deductions;
        this.meterRegistry = meterRegistry;
    }

    @Override
    @Transactional(readOnly = true)
    public InventoryView query(String sku) {
        return repository.findBySku(sku)
                .map(this::toView)
                .orElse(new InventoryView(sku, 0, 0, false));
    }

    @Override
    @Transactional(readOnly = true)
    public List<InventoryView> queryAll() {
        return repository.findAll().stream()
                .map(this::toView)
                .sorted(Comparator.comparing(InventoryView::sku))
                .toList();
    }

    @Override
    @Transactional
    public DeductResult deduct(String sku, int quantity, String deductionId) {
        String id = (deductionId == null || deductionId.isBlank())
                ? "DED-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16)
                : deductionId.trim();

        DeductionRecord existing = deductions.findByDeductionId(id).orElse(null);
        if (existing != null) {
            meterRegistry.counter("demo.inventory.deduct.replay").increment();
            log.info("inventory.deduct.replay deductionId={} sku={} success={} restored={}",
                    id, existing.getSku(), existing.isSuccess(), existing.isRestored());
            return replay(existing);
        }

        DeductResult result = applyDeduct(sku, quantity, id);
        // 并发重试靠 deduction_id 唯一约束挡住；冲突时本事务回滚，库存不会被扣两次。
        // 失败方由调用方按技术失败处理，再用对账接口确认赢家那一笔。
        deductions.save(new DeductionRecord(
                id, sku, quantity, result.remaining(), result.success(), result.reason(), Instant.now()));

        meterRegistry.counter("demo.inventory.deduct",
                "result", result.success() ? "success" : "rejected").increment();
        log.info("inventory.deduct deductionId={} sku={} qty={} success={} remaining={} reason={}",
                id, sku, quantity, result.success(), result.remaining(), result.reason());
        return result;
    }

    @Override
    @Transactional
    public RestoreResult restore(String deductionId) {
        if (deductionId == null || deductionId.isBlank()) {
            throw new IllegalArgumentException("deductionId is required");
        }
        DeductionRecord record = deductions.findByDeductionId(deductionId.trim()).orElse(null);
        if (record == null) {
            meterRegistry.counter("demo.inventory.restore", "result", "missing").increment();
            return RestoreResult.notFound(deductionId);
        }
        if (!record.isSuccess()) {
            return RestoreResult.nothingToRestore(deductionId, record.getReason());
        }
        if (record.isRestored()) {
            meterRegistry.counter("demo.inventory.restore", "result", "replay").increment();
            InventoryItem item = repository.findBySku(record.getSku()).orElse(null);
            int remaining = item == null ? record.getRemaining() : item.getAvailable();
            return RestoreResult.alreadyDone(record.getDeductionId(), record.getSku(), record.getQuantity(), remaining);
        }

        InventoryItem item = repository.findBySku(record.getSku()).orElse(null);
        if (item == null) {
            return RestoreResult.nothingToRestore(deductionId, ErrorCodes.SKU_NOT_FOUND);
        }
        item.restore(record.getQuantity());
        repository.save(item);
        record.markRestored(item.getAvailable());
        deductions.save(record);
        meterRegistry.counter("demo.inventory.restore", "result", "applied").increment();
        log.info("inventory.restore deductionId={} sku={} qty={} remaining={}",
                deductionId, record.getSku(), record.getQuantity(), item.getAvailable());
        return RestoreResult.restored(record.getDeductionId(), record.getSku(), record.getQuantity(), item.getAvailable());
    }

    @Override
    @Transactional(readOnly = true)
    public DeductionView findDeduction(String deductionId) {
        return deductions.findByDeductionId(deductionId)
                .map(record -> new DeductionView(
                        record.getDeductionId(),
                        true,
                        record.isSuccess(),
                        record.isRestored(),
                        record.getSku(),
                        record.getQuantity(),
                        record.getRemaining(),
                        record.getReason()))
                .orElseGet(() -> DeductionView.missing(deductionId));
    }

    @Override
    @Transactional
    public int resetToSeed() {
        deductions.deleteAll();
        repository.deleteAll();
        repository.flush();
        SeedData.seed(repository);
        return (int) repository.count();
    }

    private DeductResult applyDeduct(String sku, int quantity, String deductionId) {
        if (quantity <= 0) {
            return DeductResult.rejected(sku, quantity, 0, ErrorCodes.INVALID_REQUEST, deductionId);
        }
        if (quantity > maxDeductPerRequest) {
            return DeductResult.rejected(sku, quantity, 0, ErrorCodes.INVALID_REQUEST, deductionId);
        }

        InventoryItem item = repository.findBySku(sku).orElse(null);
        if (item == null) {
            return DeductResult.rejected(sku, quantity, 0, ErrorCodes.SKU_NOT_FOUND, deductionId);
        }
        if (item.getAvailable() < quantity) {
            return DeductResult.rejected(sku, quantity, item.getAvailable(), ErrorCodes.INSUFFICIENT_STOCK, deductionId);
        }

        item.deduct(quantity);
        repository.save(item);
        return DeductResult.success(sku, quantity, item.getAvailable(), deductionId);
    }

    private static DeductResult replay(DeductionRecord existing) {
        if (existing.isRestored()) {
            return DeductResult.rejected(
                    existing.getSku(), existing.getQuantity(), existing.getRemaining(),
                    ErrorCodes.ALREADY_RESTORED, existing.getDeductionId());
        }
        if (existing.isSuccess()) {
            return DeductResult.success(
                    existing.getSku(), existing.getQuantity(), existing.getRemaining(), existing.getDeductionId());
        }
        return DeductResult.rejected(
                existing.getSku(), existing.getQuantity(), existing.getRemaining(),
                existing.getReason(), existing.getDeductionId());
    }

    private InventoryView toView(InventoryItem item) {
        return new InventoryView(
                item.getSku(),
                item.getAvailable(),
                item.getReserved(),
                item.getAvailable() < lowStockThreshold);
    }
}

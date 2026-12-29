package com.demo.order.service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import com.demo.common.ApiResponse;
import com.demo.common.DeductCommand;
import com.demo.common.DeductResult;
import com.demo.common.DeductionView;
import com.demo.common.ErrorCodes;
import com.demo.common.OrderStatus;
import com.demo.common.RestoreCommand;
import com.demo.common.RestoreResult;
import com.demo.order.chaos.OrderChaosSwitch;
import com.demo.order.client.InventoryClient;
import com.demo.order.client.TracePropagation;
import com.demo.order.domain.OrderEntity;
import com.demo.order.domain.OrderRepository;
import com.demo.order.web.IdempotencyConflictException;
import com.demo.order.web.OrderResult;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import io.micrometer.core.instrument.MeterRegistry;

/**
 * 下单编排：先落 PENDING 订单，再扣库存，最后把订单推到终态。
 *
 * <p>三类业务结果仍然明确区分：
 * <ol>
 *   <li><b>CREATED</b>：库存扣减成功</li>
 *   <li><b>REJECTED</b>：业务拒绝（库存不足 / SKU 不存在 / 参数非法）——不计入熔断失败率</li>
 *   <li><b>DEGRADED</b>：上游技术失败，且对账确认库存没有被扣</li>
 * </ol>
 *
 * <p>另外两条 Saga 结果：
 * <ul>
 *   <li><b>PENDING</b>：调用超时且对账也失败，结果未知，恢复任务继续查</li>
 *   <li><b>COMPENSATED</b>：库存已扣但订单无法完成，补偿加回成功</li>
 * </ul>
 *
 * <p>客户端带 {@code Idempotency-Key} 时，同一把键重试不会二次扣库存、不会落第二笔订单。
 */
@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private static final String CIRCUIT_NAME = "inventory";
    private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("[A-Za-z0-9._:-]{8,128}");

    private final InventoryClient inventoryClient;
    private final OrderRepository repository;
    private final CircuitBreakerFactory<?, ?> circuitBreakerFactory;
    private final OrderChaosSwitch chaosSwitch;
    private final MeterRegistry meterRegistry;

    /** 本地兜底 1（几乎不可能下单成功）；真实上限由 config-server 下发（20）。 */
    @Value("${demo.order.max-quantity-per-order:1}")
    private int maxQuantityPerOrder;

    public OrderService(InventoryClient inventoryClient,
                        OrderRepository repository,
                        CircuitBreakerFactory<?, ?> circuitBreakerFactory,
                        OrderChaosSwitch chaosSwitch,
                        MeterRegistry meterRegistry) {
        this.inventoryClient = inventoryClient;
        this.repository = repository;
        this.circuitBreakerFactory = circuitBreakerFactory;
        this.chaosSwitch = chaosSwitch;
        this.meterRegistry = meterRegistry;
    }

    public OrderResult placeOrder(String sku, int quantity) {
        return placeOrder(sku, quantity, null);
    }

    public OrderResult placeOrder(String sku, int quantity, String idempotencyKey) {
        String key = normalizeKey(idempotencyKey);
        String fingerprint = fingerprint(sku, quantity);

        if (key != null) {
            OrderEntity existing = repository.findByIdempotencyKey(key).orElse(null);
            if (existing != null) {
                return replay(existing, fingerprint);
            }
        }

        if (quantity <= 0 || quantity > maxQuantityPerOrder) {
            return persistTerminal(sku, quantity, OrderStatus.REJECTED, ErrorCodes.INVALID_REQUEST,
                    null, -1, key, fingerprint);
        }

        OrderEntity order;
        try {
            order = persistPending(sku, quantity, key, fingerprint);
        } catch (DataIntegrityViolationException raced) {
            OrderEntity winner = key == null ? null : repository.findByIdempotencyKey(key).orElse(null);
            if (winner == null) {
                throw raced;
            }
            return replay(winner, fingerprint);
        }

        return executeSaga(order);
    }

    /** 恢复任务入口：把卡住的 PENDING / COMPENSATING 订单向前或向后推到终态。 */
    public int recoverStuckOrders(Instant cutoff) {
        int recovered = 0;
        for (OrderEntity order : repository.findByStatusInAndUpdatedAtBefore(
                List.of(OrderStatus.PENDING, OrderStatus.COMPENSATING), cutoff)) {
            try {
                if (order.getStatus() == OrderStatus.COMPENSATING) {
                    compensate(order, order.getErrorType());
                } else {
                    reconcileUnknown(order, order.getErrorType() == null ? "Recovery" : order.getErrorType());
                }
                recovered++;
            } catch (RuntimeException ex) {
                log.warn("order.recover.failed orderNo={} status={} : {}",
                        order.getOrderNo(), order.getStatus(), ex.toString());
            }
        }
        return recovered;
    }

    public List<OrderResult> list() {
        return repository.findAllByOrderByIdDesc().stream().map(OrderService::toResult).toList();
    }

    public OrderResult findByOrderNo(String orderNo) {
        return repository.findByOrderNo(orderNo).map(OrderService::toResult).orElse(null);
    }

    public int clearAll() {
        int size = (int) repository.count();
        repository.deleteAll();
        return size;
    }

    private OrderResult executeSaga(OrderEntity order) {
        CircuitBreaker breaker = circuitBreakerFactory.create(CIRCUIT_NAME);
        String traceId = TracePropagation.currentOrCreate();
        DeductAttempt attempt = breaker.run(
                () -> TracePropagation.call(traceId, () -> callInventory(order)),
                throwable -> DeductAttempt.technicalFailure(throwable));

        if (attempt.technicalFailure()) {
            return TracePropagation.call(traceId, () -> reconcileUnknown(order, attempt.errorType()));
        }

        DeductResult result = attempt.result();
        if (!result.success()) {
            return transition(order, OrderStatus.REJECTED, result.reason(), null, result.remaining());
        }

        if (chaosSwitch.failAfterDeduct()) {
            chaosSwitch.recordTrip();
            log.warn("order.chaos.failAfterDeduct orderNo={} sku={} qty={}",
                    order.getOrderNo(), order.getSku(), order.getQuantity());
            return TracePropagation.call(traceId, () -> compensate(order, "SimulatedPersistFailure"));
        }

        return transition(order, OrderStatus.CREATED, ErrorCodes.OK, null, result.remaining());
    }

    private DeductAttempt callInventory(OrderEntity order) {
        ApiResponse<DeductResult> response = inventoryClient.deduct(
                new DeductCommand(order.getSku(), order.getQuantity(), order.getOrderNo()));
        if (response == null || response.data() == null) {
            throw new IllegalStateException("inventory-service returned an empty body");
        }
        return DeductAttempt.ok(response.data());
    }

    /**
     * 技术失败后的对账：库存到底扣没扣，不能靠猜。
     * 查得到成功扣减 → 向前完成或向后补偿；确认没扣 → DEGRADED；查不到 → PENDING。
     */
    OrderResult reconcileUnknown(OrderEntity order, String errorType) {
        DeductionView view;
        try {
            String traceId = TracePropagation.currentOrCreate();
            ApiResponse<DeductionView> response = TracePropagation.call(traceId,
                    () -> inventoryClient.deduction(order.getOrderNo()));
            view = response == null ? null : response.data();
        } catch (RuntimeException ex) {
            log.warn("order.reconcile.queryFailed orderNo={} : {}", order.getOrderNo(), ex.toString());
            return transition(order, OrderStatus.PENDING, ErrorCodes.OUTCOME_UNKNOWN, errorType, -1);
        }

        if (view == null) {
            return transition(order, OrderStatus.PENDING, ErrorCodes.OUTCOME_UNKNOWN, errorType, -1);
        }
        if (view.found() && view.success() && !view.restored()) {
            if (chaosSwitch.failAfterDeduct()) {
                chaosSwitch.recordTrip();
                return compensate(order, errorType);
            }
            log.info("order.reconcile.forward orderNo={} remaining={}", order.getOrderNo(), view.remaining());
            return transition(order, OrderStatus.CREATED, ErrorCodes.OK, errorType, view.remaining());
        }
        if (view.found() && view.restored()) {
            return transition(order, OrderStatus.COMPENSATED, ErrorCodes.SAGA_COMPENSATED, errorType, view.remaining());
        }
        if (view.found() && !view.success()) {
            return transition(order, OrderStatus.REJECTED, view.reason(), null, view.remaining());
        }
        return transition(order, OrderStatus.DEGRADED, ErrorCodes.UPSTREAM_UNAVAILABLE, errorType, -1);
    }

    private OrderResult compensate(OrderEntity order, String errorType) {
        transition(order, OrderStatus.COMPENSATING, ErrorCodes.SAGA_COMPENSATING, errorType, -1);
        try {
            String traceId = TracePropagation.currentOrCreate();
            ApiResponse<RestoreResult> response = TracePropagation.call(traceId,
                    () -> inventoryClient.restore(new RestoreCommand(order.getOrderNo())));
            RestoreResult restored = response == null ? null : response.data();
            if (restored != null && restored.found() && (restored.restored() || restored.alreadyDone())) {
                meterRegistry.counter("demo.saga.compensations", "result", "applied").increment();
                log.info("order.compensate.done orderNo={} remaining={}", order.getOrderNo(), restored.remaining());
                return transition(order, OrderStatus.COMPENSATED, ErrorCodes.SAGA_COMPENSATED,
                        errorType, restored.remaining());
            }
            if (restored != null && !restored.found()) {
                // 对账显示没扣到，无需补偿
                return transition(order, OrderStatus.DEGRADED, ErrorCodes.UPSTREAM_UNAVAILABLE, errorType, -1);
            }
        } catch (RuntimeException ex) {
            log.warn("order.compensate.failed orderNo={} : {}", order.getOrderNo(), ex.toString());
        }
        meterRegistry.counter("demo.saga.compensations", "result", "deferred").increment();
        return transition(order, OrderStatus.COMPENSATING, ErrorCodes.SAGA_COMPENSATING, errorType, -1);
    }

    private OrderResult replay(OrderEntity existing, String fingerprint) {
        if (existing.getRequestFingerprint() != null && !existing.getRequestFingerprint().equals(fingerprint)) {
            throw new IdempotencyConflictException(existing.getIdempotencyKey());
        }
        meterRegistry.counter("demo.orders.idempotent_replay").increment();
        log.info("order.idempotent.replay key={} orderNo={} status={}",
                existing.getIdempotencyKey(), existing.getOrderNo(), existing.getStatus());

        if (existing.getStatus() == OrderStatus.PENDING) {
            return reconcileUnknown(existing, existing.getErrorType());
        }
        if (existing.getStatus() == OrderStatus.COMPENSATING) {
            return compensate(existing, existing.getErrorType());
        }
        if (existing.getStatus() == OrderStatus.DEGRADED) {
            // 上次确认没扣成。允许同一把键再试一次，避免把一次瞬时故障钉死。
            existing.transition(OrderStatus.PENDING, ErrorCodes.OK, null, -1);
            repository.save(existing);
            return executeSaga(existing);
        }
        return toResult(existing);
    }

    private OrderEntity persistPending(String sku, int quantity, String key, String fingerprint) {
        String orderNo = "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Instant now = Instant.now();
        OrderEntity entity = new OrderEntity(orderNo, sku, quantity, OrderStatus.PENDING,
                ErrorCodes.OK, null, -1, now, key, fingerprint);
        return repository.save(entity);
    }

    private OrderResult persistTerminal(String sku, int quantity, OrderStatus status,
                                        String reason, String errorType, int remaining,
                                        String key, String fingerprint) {
        String orderNo = "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        Instant now = Instant.now();
        OrderEntity entity = new OrderEntity(orderNo, sku, quantity, status, reason, errorType,
                remaining, now, key, fingerprint);
        repository.save(entity);
        meterRegistry.counter("demo.orders.placed", "status", status.name()).increment();
        return toResult(entity);
    }

    private OrderResult transition(OrderEntity order, OrderStatus status, String reason,
                                   String errorType, int remaining) {
        order.transition(status, reason, errorType, remaining);
        repository.save(order);
        meterRegistry.counter("demo.orders.placed", "status", status.name()).increment();
        log.info("order.transition orderNo={} sku={} qty={} status={} reason={} remaining={}",
                order.getOrderNo(), order.getSku(), order.getQuantity(), status, reason, remaining);
        return toResult(order);
    }

    static String fingerprint(String sku, int quantity) {
        return sku + ":" + quantity;
    }

    static String normalizeKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }
        String key = idempotencyKey.trim();
        if (!IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw new IllegalArgumentException("Idempotency-Key must be 8-128 chars of [A-Za-z0-9._:-]");
        }
        return key;
    }

    private static OrderResult toResult(OrderEntity entity) {
        return new OrderResult(entity.getOrderNo(), entity.getSku(), entity.getQuantity(),
                entity.getStatus(), entity.getReason(), entity.getErrorType(), entity.getRemaining(),
                entity.getCreatedAt());
    }

    private record DeductAttempt(DeductResult result, boolean technicalFailure, String errorType) {
        static DeductAttempt ok(DeductResult result) {
            return new DeductAttempt(result, false, null);
        }

        static DeductAttempt technicalFailure(Throwable throwable) {
            return new DeductAttempt(null, true, throwable.getClass().getSimpleName());
        }
    }
}

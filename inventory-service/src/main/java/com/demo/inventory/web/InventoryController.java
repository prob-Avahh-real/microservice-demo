package com.demo.inventory.web;

import java.util.List;

import com.demo.common.ApiResponse;
import com.demo.common.DeductCommand;
import com.demo.common.DeductResult;
import com.demo.common.DeductionView;
import com.demo.common.InventoryView;
import com.demo.common.RestoreCommand;
import com.demo.common.RestoreResult;
import com.demo.inventory.chaos.ChaosSwitch;
import com.demo.inventory.service.InventoryService;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 库存对外接口。网关会把 /api/inventory/** 去掉 /api 前缀后路由到这里。 */
@RestController
@RequestMapping("/inventory")
public class InventoryController {

    private final InventoryService inventoryService;
    private final ChaosSwitch chaosSwitch;

    public InventoryController(InventoryService inventoryService, ChaosSwitch chaosSwitch) {
        this.inventoryService = inventoryService;
        this.chaosSwitch = chaosSwitch;
    }

    @GetMapping("/_list")
    public ApiResponse<List<InventoryView>> list() {
        return ApiResponse.ok(inventoryService.queryAll());
    }

    @GetMapping("/deductions/{deductionId}")
    public ApiResponse<DeductionView> deduction(@PathVariable String deductionId) {
        return ApiResponse.ok(inventoryService.findDeduction(deductionId));
    }

    @GetMapping("/{sku}")
    public ApiResponse<InventoryView> query(@PathVariable String sku) {
        return ApiResponse.ok(inventoryService.query(sku));
    }

    @PostMapping("/deduct")
    public ApiResponse<DeductResult> deduct(@RequestBody @Valid DeductCommand command) {
        chaosSwitch.guard();
        DeductResult result = inventoryService.deduct(command.sku(), command.quantity(), command.deductionId());
        chaosSwitch.maybeDelayAfterDeduct();
        return ApiResponse.ok(result);
    }

    @PostMapping("/restore")
    public ApiResponse<RestoreResult> restore(@RequestBody @Valid RestoreCommand command) {
        return ApiResponse.ok(inventoryService.restore(command.deductionId()));
    }

    /**
     * 故障注入：打开后所有库存写接口返回 503，让调用方熔断器跳开。
     * 这个开关本身**不受注入影响**，否则打开了就关不掉。
     */
    @PostMapping("/chaos")
    public ApiResponse<ChaosState> chaos(@RequestParam boolean enabled) {
        chaosSwitch.toggle(enabled);
        return ApiResponse.ok(state());
    }

    /**
     * 结果未知注入：扣减提交后再拖延，让调用方读超时。
     * 对账查询不受影响，Saga 才能判断库存其实已经扣了。
     */
    @PostMapping("/chaos/timeout-after-deduct")
    public ApiResponse<ChaosState> timeoutAfterDeduct(@RequestParam boolean enabled) {
        chaosSwitch.toggleTimeoutAfterDeduct(enabled);
        return ApiResponse.ok(state());
    }

    @GetMapping("/chaos")
    public ApiResponse<ChaosState> chaosState() {
        return ApiResponse.ok(state());
    }

    /** 仅用于让测试 / E2E 可重复运行（恢复种子库存并清空扣减台账）。 */
    @PostMapping("/_reset")
    public ApiResponse<Integer> reset() {
        chaosSwitch.toggle(false);
        chaosSwitch.toggleTimeoutAfterDeduct(false);
        return ApiResponse.ok(inventoryService.resetToSeed());
    }

    private ChaosState state() {
        return new ChaosState(
                chaosSwitch.enabled(),
                chaosSwitch.timeoutAfterDeduct(),
                chaosSwitch.tripCount());
    }

    public record ChaosState(boolean enabled, boolean timeoutAfterDeduct, int tripCount) {
    }
}

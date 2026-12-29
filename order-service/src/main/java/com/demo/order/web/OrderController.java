package com.demo.order.web;

import java.util.List;
import java.util.Map;

import com.demo.common.ApiResponse;
import com.demo.common.IdempotencyHeaders;
import com.demo.order.chaos.OrderChaosSwitch;
import com.demo.order.service.OrderService;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 订单对外接口。网关把 /api/orders/** 去掉 /api 前缀后路由到这里。 */
@RestController
@RequestMapping("/orders")
public class OrderController {

    private final OrderService orderService;
    private final OrderChaosSwitch chaosSwitch;

    public OrderController(OrderService orderService, OrderChaosSwitch chaosSwitch) {
        this.orderService = orderService;
        this.chaosSwitch = chaosSwitch;
    }

    @PostMapping
    public ApiResponse<OrderResult> place(
            @RequestBody @Valid PlaceOrderRequest request,
            @RequestHeader(value = IdempotencyHeaders.IDEMPOTENCY_KEY, required = false) String idempotencyKey) {
        return ApiResponse.ok(orderService.placeOrder(request.sku(), request.quantity(), idempotencyKey));
    }

    @GetMapping
    public ApiResponse<List<OrderResult>> list() {
        return ApiResponse.ok(orderService.list());
    }

    @GetMapping("/chaos")
    public ApiResponse<Map<String, Object>> chaosState() {
        return ApiResponse.ok(Map.of(
                "failAfterDeduct", chaosSwitch.failAfterDeduct(),
                "tripCount", chaosSwitch.tripCount()));
    }

    /**
     * 故障注入：库存扣成功后故意让订单无法完成，用来验收补偿。
     * 开关本身不受注入影响。
     */
    @PostMapping("/chaos")
    public ApiResponse<Map<String, Object>> chaos(@RequestParam boolean failAfterDeduct) {
        chaosSwitch.toggleFailAfterDeduct(failAfterDeduct);
        return chaosState();
    }

    @GetMapping("/{orderNo}")
    public ResponseEntity<ApiResponse<OrderResult>> find(@PathVariable String orderNo) {
        OrderResult result = orderService.findByOrderNo(orderNo);
        if (result == null) {
            return ResponseEntity.status(404)
                    .body(ApiResponse.fail("ORDER_NOT_FOUND", "no order with orderNo=" + orderNo));
        }
        return ResponseEntity.ok(ApiResponse.ok(result));
    }

    /** 仅用于让 E2E 可重复运行（清空订单表）。 */
    @PostMapping("/_reset")
    public ApiResponse<Integer> reset() {
        chaosSwitch.toggleFailAfterDeduct(false);
        return ApiResponse.ok(orderService.clearAll());
    }
}

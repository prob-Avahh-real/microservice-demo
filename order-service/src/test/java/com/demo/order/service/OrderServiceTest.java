package com.demo.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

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
import com.demo.order.domain.OrderEntity;
import com.demo.order.domain.OrderRepository;
import com.demo.order.web.IdempotencyConflictException;
import com.demo.order.web.OrderResult;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cloud.client.circuitbreaker.CircuitBreaker;
import org.springframework.cloud.client.circuitbreaker.CircuitBreakerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/**
 * 下单编排三条路径的单测 —— 纯逻辑，不起 Spring 上下文。
 *
 * <p>熔断器用**手写的直通替身**：调用成功就返回、抛异常就走 fallback。
 * 这正是此处要验的语义（「技术失败有没有被降级接住、业务拒绝有没有被误当失败」）。
 *
 * <p>「真实熔断器在连续失败后真的打开」不在这里假装验证 —— 那需要真实进程间调用，
 * 由 scripts/e2e.sh 负责（会观察到 CallNotPermittedException）。
 */
@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private InventoryClient inventoryClient;

    @Mock
    private OrderRepository repository;

    @Mock
    private CircuitBreakerFactory<?, ?> circuitBreakerFactory;

    /** CircuitBreaker 的 run 是泛型方法，lambda 实现不了，必须写成匿名类。 */
    private static final CircuitBreaker PASS_THROUGH = new CircuitBreaker() {
        @Override
        public <T> T run(Supplier<T> toRun, Function<Throwable, T> fallback) {
            try {
                return toRun.get();
            } catch (Throwable throwable) {
                return fallback.apply(throwable);
            }
        }
    };

    private OrderChaosSwitch chaosSwitch;
    private OrderService orderService;

    @BeforeEach
    void setUp() {
        lenient().when(circuitBreakerFactory.create(anyString())).thenReturn(PASS_THROUGH);
        lenient().when(repository.save(any(OrderEntity.class))).thenAnswer(invocation -> invocation.getArgument(0));
        chaosSwitch = new OrderChaosSwitch();
        orderService = new OrderService(
                inventoryClient, repository, circuitBreakerFactory, chaosSwitch, new SimpleMeterRegistry());
        ReflectionTestUtils.setField(orderService, "maxQuantityPerOrder", 20);
    }

    @Test
    @DisplayName("路径1：库存扣减成功 → CREATED，剩余量来自下游返回值")
    void placeOrder_created() {
        when(inventoryClient.deduct(any(DeductCommand.class)))
                .thenReturn(ApiResponse.ok(DeductResult.success("APPLE", 3, 97)));

        OrderResult result = orderService.placeOrder("APPLE", 3);

        assertThat(result.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(result.reason()).isEqualTo(ErrorCodes.OK);
        assertThat(result.remaining()).isEqualTo(97);
        assertThat(result.orderNo()).startsWith("ORD-");
        verify(repository, times(2)).save(any(OrderEntity.class));
    }

    @Test
    @DisplayName("路径2：库存不足 → REJECTED（业务拒绝，不抛异常、不计入熔断失败率）")
    void placeOrder_rejectedByBusiness() {
        when(inventoryClient.deduct(any(DeductCommand.class)))
                .thenReturn(ApiResponse.ok(DeductResult.rejected("APPLE", 500, 100, ErrorCodes.INSUFFICIENT_STOCK)));

        OrderResult result = orderService.placeOrder("APPLE", 5);

        assertThat(result.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.reason()).isEqualTo(ErrorCodes.INSUFFICIENT_STOCK);
        assertThat(result.remaining()).isEqualTo(100);
    }

    @Test
    @DisplayName("路径3：下游技术失败且对账确认未扣库存 → DEGRADED")
    void placeOrder_degradedWhenUpstreamFails() {
        when(inventoryClient.deduct(any(DeductCommand.class)))
                .thenThrow(new IllegalStateException("connection refused"));
        when(inventoryClient.deduction(anyString()))
                .thenReturn(ApiResponse.ok(DeductionView.missing("ORD-X")));

        OrderResult result = orderService.placeOrder("APPLE", 2);

        assertThat(result.status()).isEqualTo(OrderStatus.DEGRADED);
        assertThat(result.reason()).isEqualTo(ErrorCodes.UPSTREAM_UNAVAILABLE);
        assertThat(result.errorType()).isEqualTo("IllegalStateException");
        verify(repository, times(2)).save(any(OrderEntity.class));
    }

    @Test
    @DisplayName("下游返回空 body 也算技术失败（不会被当成成功）")
    void placeOrder_emptyBodyIsFailure() {
        when(inventoryClient.deduct(any(DeductCommand.class))).thenReturn(null);
        when(inventoryClient.deduction(anyString()))
                .thenReturn(ApiResponse.ok(DeductionView.missing("ORD-X")));

        OrderResult result = orderService.placeOrder("APPLE", 2);

        assertThat(result.status()).isEqualTo(OrderStatus.DEGRADED);
        assertThat(result.reason()).isEqualTo(ErrorCodes.UPSTREAM_UNAVAILABLE);
    }

    @Test
    @DisplayName("超过配置的单笔上限 → REJECTED，且根本不去调用下游")
    void placeOrder_rejectsOverLimitWithoutCallingDownstream() {
        OrderResult result = orderService.placeOrder("APPLE", 21);

        assertThat(result.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.reason()).isEqualTo(ErrorCodes.INVALID_REQUEST);
        verify(inventoryClient, never()).deduct(any(DeductCommand.class));
    }

    @Test
    @DisplayName("数量 <= 0 → REJECTED")
    void placeOrder_rejectsNonPositiveQuantity() {
        assertThat(orderService.placeOrder("APPLE", 0).reason()).isEqualTo(ErrorCodes.INVALID_REQUEST);
        assertThat(orderService.placeOrder("APPLE", -5).reason()).isEqualTo(ErrorCodes.INVALID_REQUEST);
    }

    @Test
    @DisplayName("同一把 Idempotency-Key 重试 → 回放原订单，不再扣库存")
    void placeOrder_idempotentReplay() {
        OrderEntity existing = new OrderEntity(
                "ORD-REPLAY1", "APPLE", 3, OrderStatus.CREATED, ErrorCodes.OK, null, 97,
                Instant.now(), "idem-key-01", "APPLE:3");
        when(repository.findByIdempotencyKey("idem-key-01")).thenReturn(Optional.of(existing));

        OrderResult result = orderService.placeOrder("APPLE", 3, "idem-key-01");

        assertThat(result.orderNo()).isEqualTo("ORD-REPLAY1");
        assertThat(result.status()).isEqualTo(OrderStatus.CREATED);
        verify(inventoryClient, never()).deduct(any(DeductCommand.class));
    }

    @Test
    @DisplayName("同一把 Idempotency-Key 配不同数量 → 冲突，不落第二笔")
    void placeOrder_idempotencyConflict() {
        OrderEntity existing = new OrderEntity(
                "ORD-REPLAY1", "APPLE", 3, OrderStatus.CREATED, ErrorCodes.OK, null, 97,
                Instant.now(), "idem-key-01", "APPLE:3");
        when(repository.findByIdempotencyKey("idem-key-01")).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> orderService.placeOrder("APPLE", 4, "idem-key-01"))
                .isInstanceOf(IdempotencyConflictException.class);
        verify(inventoryClient, never()).deduct(any(DeductCommand.class));
    }

    @Test
    @DisplayName("扣减成功后订单无法完成 → 补偿加回库存，状态 COMPENSATED")
    void placeOrder_compensatesWhenFailAfterDeduct() {
        chaosSwitch.toggleFailAfterDeduct(true);
        when(inventoryClient.deduct(any(DeductCommand.class)))
                .thenReturn(ApiResponse.ok(DeductResult.success("APPLE", 2, 98)));
        when(inventoryClient.restore(any(RestoreCommand.class)))
                .thenReturn(ApiResponse.ok(RestoreResult.restored("ORD-X", "APPLE", 2, 100)));

        OrderResult result = orderService.placeOrder("APPLE", 2);

        assertThat(result.status()).isEqualTo(OrderStatus.COMPENSATED);
        assertThat(result.reason()).isEqualTo(ErrorCodes.SAGA_COMPENSATED);
        verify(inventoryClient, times(1)).restore(any(RestoreCommand.class));
    }

    @Test
    @DisplayName("调用超时但对账发现库存已扣 → 向前恢复为 CREATED，而不是假装没扣")
    void placeOrder_forwardRecoversWhenDeductionExists() {
        when(inventoryClient.deduct(any(DeductCommand.class)))
                .thenThrow(new IllegalStateException("Read timed out"));
        when(inventoryClient.deduction(anyString())).thenAnswer(invocation -> {
            String orderNo = invocation.getArgument(0);
            return ApiResponse.ok(new DeductionView(orderNo, true, true, false, "APPLE", 2, 98, ErrorCodes.OK));
        });

        OrderResult result = orderService.placeOrder("APPLE", 2);

        assertThat(result.status()).isEqualTo(OrderStatus.CREATED);
        assertThat(result.remaining()).isEqualTo(98);
        verify(inventoryClient, never()).restore(any(RestoreCommand.class));
    }

    @Test
    @DisplayName("技术失败且对账也失败 → PENDING，remaining=-1，不涂成成功或假降级")
    void placeOrder_pendingWhenOutcomeUnknown() {
        when(inventoryClient.deduct(any(DeductCommand.class)))
                .thenThrow(new IllegalStateException("connection refused"));
        when(inventoryClient.deduction(anyString()))
                .thenThrow(new IllegalStateException("query failed"));

        OrderResult result = orderService.placeOrder("APPLE", 2);

        assertThat(result.status()).isEqualTo(OrderStatus.PENDING);
        assertThat(result.reason()).isEqualTo(ErrorCodes.OUTCOME_UNKNOWN);
        assertThat(result.remaining()).isEqualTo(-1);
    }
}

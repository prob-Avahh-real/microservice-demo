package com.demo.common;

/**
 * 订单状态。
 *
 * <ul>
 *   <li>{@code CREATED} / {@code REJECTED} / {@code DEGRADED}：原有三态，语义不变</li>
 *   <li>{@code PENDING}：订单已落库，库存结果尚未确认（对账中）</li>
 *   <li>{@code COMPENSATING}：确认已扣库存，但订单无法完成，正在加回</li>
 *   <li>{@code COMPENSATED}：补偿完成，库存已回到扣减前</li>
 * </ul>
 *
 * DEGRADED = 下游不可用且确认未扣库存；与 REJECTED（业务性拒绝）和 COMPENSATED（已回滚）都不同。
 */
public enum OrderStatus {
    PENDING,
    CREATED,
    REJECTED,
    DEGRADED,
    COMPENSATING,
    COMPENSATED
}

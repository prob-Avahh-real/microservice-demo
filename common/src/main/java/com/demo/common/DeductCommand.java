package com.demo.common;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;

/**
 * 扣减库存指令。这是 order-service 与 inventory-service 之间的契约。
 *
 * <p>{@code deductionId} 是库存侧的幂等键：同一把键重试不会二次扣减。
 * 直连库存、不传该字段时，库存服务会自行生成一把，此时重试不具备幂等性。
 */
public record DeductCommand(
        @NotBlank String sku,
        @Min(1) int quantity,
        String deductionId) {

    public DeductCommand(String sku, int quantity) {
        this(sku, quantity, null);
    }
}

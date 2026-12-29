package com.demo.common;

/**
 * 一次扣减的对账视图。Saga 在「调用超时、结果未知」时靠它判断库存到底扣没扣。
 *
 * @param found     是否存在该 deductionId
 * @param success   当时扣减是否成功
 * @param restored  是否已经补偿加回
 * @param remaining 扣减后剩余量；未知时为 -1
 */
public record DeductionView(
        String deductionId,
        boolean found,
        boolean success,
        boolean restored,
        String sku,
        int quantity,
        int remaining,
        String reason) {

    public static DeductionView missing(String deductionId) {
        return new DeductionView(deductionId, false, false, false, null, 0, -1, ErrorCodes.DEDUCTION_NOT_FOUND);
    }
}

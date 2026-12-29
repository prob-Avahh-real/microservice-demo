package com.demo.common;

/**
 * 补偿结果。
 *
 * @param restored     本次是否执行了加回（已经补偿过则为 false，但仍算成功）
 * @param alreadyDone  此前已经补偿过
 * @param found        是否找到对应扣减记录
 */
public record RestoreResult(
        String deductionId,
        String sku,
        int quantity,
        int remaining,
        boolean restored,
        boolean alreadyDone,
        boolean found,
        String reason) {

    public static RestoreResult restored(String deductionId, String sku, int quantity, int remaining) {
        return new RestoreResult(deductionId, sku, quantity, remaining, true, false, true, ErrorCodes.OK);
    }

    public static RestoreResult alreadyDone(String deductionId, String sku, int quantity, int remaining) {
        return new RestoreResult(deductionId, sku, quantity, remaining, false, true, true, ErrorCodes.OK);
    }

    public static RestoreResult notFound(String deductionId) {
        return new RestoreResult(deductionId, null, 0, -1, false, false, false, ErrorCodes.DEDUCTION_NOT_FOUND);
    }

    public static RestoreResult nothingToRestore(String deductionId, String reason) {
        return new RestoreResult(deductionId, null, 0, -1, false, false, true, reason);
    }
}

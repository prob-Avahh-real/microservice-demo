package com.demo.common;

/**
 * 机器可判定的失败码。E2E 脚本按这些常量断言，不按中文文案断言。
 */
public final class ErrorCodes {

    public static final String OK = "OK";

    /** 库存不足（业务拒绝，上游是健康的）。 */
    public static final String INSUFFICIENT_STOCK = "INSUFFICIENT_STOCK";

    /** SKU 不存在。 */
    public static final String SKU_NOT_FOUND = "SKU_NOT_FOUND";

    /** 参数非法。 */
    public static final String INVALID_REQUEST = "INVALID_REQUEST";

    /** 上游服务不可用 / 熔断打开 → 这里才是「降级」，与业务拒绝区分开。 */
    public static final String UPSTREAM_UNAVAILABLE = "UPSTREAM_UNAVAILABLE";

    /** 上游被故障注入开关打开（用于验证熔断真的会跳）。 */
    public static final String CHAOS_INJECTED = "CHAOS_INJECTED";

    /** 同一把 Idempotency-Key 配了不同的请求体。 */
    public static final String IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT";

    /** 同一把 Idempotency-Key 的请求仍在处理中。 */
    public static final String IDEMPOTENCY_IN_PROGRESS = "IDEMPOTENCY_IN_PROGRESS";

    /** 扣减成功后订单无法完成，库存已补偿加回。 */
    public static final String SAGA_COMPENSATED = "SAGA_COMPENSATED";

    /** 补偿尚未完成，恢复任务会继续重试。 */
    public static final String SAGA_COMPENSATING = "SAGA_COMPENSATING";

    /** 扣减结果未知，订单停在 PENDING，等待对账或客户端用同一把幂等键重试。 */
    public static final String OUTCOME_UNKNOWN = "OUTCOME_UNKNOWN";

    /** 找不到对应的扣减记录。 */
    public static final String DEDUCTION_NOT_FOUND = "DEDUCTION_NOT_FOUND";

    /** 该扣减已经补偿过，不能再按成功扣减重放。 */
    public static final String ALREADY_RESTORED = "ALREADY_RESTORED";

    private ErrorCodes() {
    }
}

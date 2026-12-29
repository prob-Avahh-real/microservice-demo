package com.demo.common;

/** 下单幂等键。客户端重试时带上同一把键，服务端保证库存只扣一次、订单只落一笔。 */
public final class IdempotencyHeaders {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private IdempotencyHeaders() {
    }
}

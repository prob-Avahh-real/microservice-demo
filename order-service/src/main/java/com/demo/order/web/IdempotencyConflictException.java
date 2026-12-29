package com.demo.order.web;

/** 同一把 Idempotency-Key 配了不同的 sku/quantity。 */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(String key) {
        super("Idempotency-Key " + key + " was reused with a different request body");
    }
}

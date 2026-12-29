package com.demo.order.client;

import java.util.UUID;
import java.util.function.Supplier;

import com.demo.common.TraceHeaders;

import org.slf4j.MDC;

/**
 * 熔断器 / TimeLimiter 会把调用切到别的线程，MDC 不会自动跟过去。
 * 在请求线程上先抓住 traceId，再在工作线程里放回去，Feign 拦截器才能继续向下游传。
 */
public final class TracePropagation {

    private TracePropagation() {
    }

    public static String currentOrCreate() {
        String traceId = MDC.get(TraceHeaders.MDC_KEY);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }
        return traceId;
    }

    public static <T> T call(String traceId, Supplier<T> action) {
        String previous = MDC.get(TraceHeaders.MDC_KEY);
        MDC.put(TraceHeaders.MDC_KEY, traceId);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                MDC.remove(TraceHeaders.MDC_KEY);
            } else {
                MDC.put(TraceHeaders.MDC_KEY, previous);
            }
        }
    }
}

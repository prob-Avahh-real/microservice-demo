package com.demo.common;

/** 跨服务追踪头。网关生成或透传，下游服务写入 MDC 并继续向下游传递。 */
public final class TraceHeaders {

    public static final String TRACE_ID = "X-Trace-Id";
    public static final String MDC_KEY = "traceId";

    private TraceHeaders() {
    }
}

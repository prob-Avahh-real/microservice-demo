package com.demo.order.client;

import com.demo.common.TraceHeaders;

import org.slf4j.MDC;
import org.springframework.stereotype.Component;

import feign.RequestInterceptor;
import feign.RequestTemplate;

/** 把当前请求的 X-Trace-Id 继续传给 inventory-service。 */
@Component
public class TraceIdFeignInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        String traceId = MDC.get(TraceHeaders.MDC_KEY);
        if (traceId != null && !traceId.isBlank()) {
            template.header(TraceHeaders.TRACE_ID, traceId);
        }
    }
}

package com.demo.gateway;

import java.util.UUID;

import com.demo.common.TraceHeaders;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;

import reactor.core.publisher.Mono;

/**
 * 给每个请求打一个 traceId，回写到响应头并出现在访问日志里。
 * 做成 WebFilter 而不是 Gateway GlobalFilter：后者只管路由请求，
 * actuator 这类网关本地端点会漏掉，排查时锚点就不完整。
 */
@Component
public class TraceIdFilter implements WebFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(TraceIdFilter.class);

    public static final String TRACE_HEADER = TraceHeaders.TRACE_ID;

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String traceId = exchange.getRequest().getHeaders().getFirst(TRACE_HEADER);
        if (traceId == null || traceId.isBlank()) {
            traceId = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }

        String path = exchange.getRequest().getURI().getRawPath();
        String method = exchange.getRequest().getMethod().name();
        ServerHttpRequest mutated = exchange.getRequest().mutate().header(TRACE_HEADER, traceId).build();
        final String tid = traceId;
        // 下游服务也会回写 X-Trace-Id。提交前 set 一次，避免客户端看到两个同名头。
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set(TRACE_HEADER, tid);
            return Mono.empty();
        });

        long start = System.nanoTime();
        MDC.put(TraceHeaders.MDC_KEY, tid);
        return chain.filter(exchange.mutate().request(mutated).build())
                .doOnSuccess(ignored -> log.info("{} {} -> {} traceId={} cost={}ms",
                        method, path,
                        exchange.getResponse().getStatusCode() == null ? "?" : exchange.getResponse().getStatusCode().value(),
                        tid, (System.nanoTime() - start) / 1_000_000))
                .doOnError(error -> log.warn("{} {} -> ERROR traceId={} : {}",
                        method, path, tid, error.toString()))
                .doFinally(signal -> MDC.remove(TraceHeaders.MDC_KEY));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}

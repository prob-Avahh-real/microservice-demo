package com.demo.order.service;

import java.time.Instant;

import com.demo.order.client.TracePropagation;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 进程内恢复：把卡在 PENDING / COMPENSATING 的订单继续对账或补偿。
 * 不引入外部调度器，符合本工程零中间件的约束。H2 内存库重启即丢，恢复窗口只覆盖进程存活期间。
 */
@Component
public class OrderRecoveryJob {

    private static final Logger log = LoggerFactory.getLogger(OrderRecoveryJob.class);

    private final OrderService orderService;

    @Value("${demo.order.recovery-min-age-ms:1500}")
    private long minAgeMs;

    public OrderRecoveryJob(OrderService orderService) {
        this.orderService = orderService;
    }

    @Scheduled(fixedDelayString = "${demo.order.recovery-interval-ms:1000}")
    public void recover() {
        Instant cutoff = Instant.now().minusMillis(minAgeMs);
        int recovered = TracePropagation.call("recover-" + TracePropagation.currentOrCreate(),
                () -> orderService.recoverStuckOrders(cutoff));
        if (recovered > 0) {
            log.info("order.recover.batch size={}", recovered);
        }
    }
}

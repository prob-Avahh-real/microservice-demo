package com.demo.inventory.chaos;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * 故障注入开关 —— 存在的唯一理由：让「熔断降级」和「结果未知」可被真实触发与验收。
 *
 * <p>两种互不替代的注入：
 * <ul>
 *   <li>{@code enabled}：写接口在扣减**之前**睡 {@code delayMillis} 再抛 503。
 *       调用方看到失败，库存没动。用来验熔断。</li>
 *   <li>{@code timeoutAfterDeduct}：扣减**已经提交**之后再睡过 Feign 读超时。
 *       调用方看到超时，库存其实已经扣了。用来验 Saga 对账 / 向前恢复。</li>
 * </ul>
 *
 * <p>对账查询与补偿接口不受这两种注入影响，否则故障期间 Saga 无法判断「到底扣没扣」。
 */
@Component
public class ChaosSwitch {

    private final AtomicBoolean enabled = new AtomicBoolean(false);
    private final AtomicBoolean timeoutAfterDeduct = new AtomicBoolean(false);
    private final AtomicInteger tripCount = new AtomicInteger();

    @Value("${demo.chaos.delay-millis:500}")
    private long delayMillis;

    @Value("${demo.chaos.timeout-after-deduct-millis:2000}")
    private long timeoutAfterDeductMillis;

    public boolean enabled() {
        return enabled.get();
    }

    public boolean timeoutAfterDeduct() {
        return timeoutAfterDeduct.get();
    }

    public boolean toggle(boolean on) {
        enabled.set(on);
        if (!on) {
            tripCount.set(0);
        }
        return enabled.get();
    }

    public boolean toggleTimeoutAfterDeduct(boolean on) {
        timeoutAfterDeduct.set(on);
        return timeoutAfterDeduct.get();
    }

    /** 记录一次被注入的故障，供 /chaos 查询，验收时能确认故障真的发生过。 */
    public void recordTrip() {
        tripCount.incrementAndGet();
    }

    /**
     * 业务接口入口处的守卫：开关打开时先延迟再抛 503，让调用方熔断器真的跳开。
     * 做成方法而不是散落在各个 controller 里的 if，是为了只有一处「怎么注入故障」的定义。
     */
    public void guard() {
        if (!enabled.get()) {
            return;
        }
        recordTrip();
        sleep(delayMillis);
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "chaos injection is ON: inventory-service is simulating an outage");
    }

    /** 扣减已提交后调用：让调用方 Feign 读超时，制造「结果未知」。 */
    public void maybeDelayAfterDeduct() {
        if (!timeoutAfterDeduct.get()) {
            return;
        }
        recordTrip();
        sleep(timeoutAfterDeductMillis);
    }

    public int tripCount() {
        return tripCount.get();
    }

    public long delayMillis() {
        return delayMillis;
    }

    public long timeoutAfterDeductMillis() {
        return timeoutAfterDeductMillis;
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

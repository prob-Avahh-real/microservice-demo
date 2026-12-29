package com.demo.order.chaos;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Component;

/**
 * 订单侧故障注入：库存已经扣成功之后，故意让订单无法进入 CREATED。
 * 用来验收 Saga 补偿——库存必须被加回去，不能 silently 少货。
 */
@Component
public class OrderChaosSwitch {

    private final AtomicBoolean failAfterDeduct = new AtomicBoolean(false);
    private final AtomicInteger tripCount = new AtomicInteger();

    public boolean failAfterDeduct() {
        return failAfterDeduct.get();
    }

    public boolean toggleFailAfterDeduct(boolean on) {
        failAfterDeduct.set(on);
        if (!on) {
            tripCount.set(0);
        }
        return failAfterDeduct.get();
    }

    public void recordTrip() {
        tripCount.incrementAndGet();
    }

    public int tripCount() {
        return tripCount.get();
    }
}

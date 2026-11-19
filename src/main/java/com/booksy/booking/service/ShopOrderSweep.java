package com.booksy.booking.service;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** FG-W6-09: shop orders left unpaid past the hold are expired and any wallet credit on them returned. */
@Component
@Slf4j
public class ShopOrderSweep {

    private final ShopOrderService orders;

    public ShopOrderSweep(ShopOrderService orders) {
        this.orders = orders;
    }

    @Scheduled(fixedDelayString = "${booking.shop-order-sweep-ms:600000}", initialDelay = 180000)
    @SchedulerLock(name = "shopOrderExpiry", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    public void run() {
        try {
            int n = orders.expireStale();
            if (n > 0) log.info("Expired {} unpaid shop order(s)", n);
        } catch (Exception e) {
            log.warn("Shop order sweep failed: {}", e.toString());
        }
    }
}

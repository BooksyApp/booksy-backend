package com.booksy.growth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Ends promotions whose paid window is over and re-derives {@code businesses.is_promoted}, which
 * is true only while a promotion (paid or admin-granted) is running.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PromotionExpiryJob {

    private final PromotionService promotions;

    @Scheduled(cron = "${promotions.expiry.cron:0 */5 * * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "promotionExpiry", lockAtMostFor = "PT10M", lockAtLeastFor = "PT30S")
    public void run() {
        try {
            promotions.expire();
        } catch (Exception e) {
            log.error("Promotion expiry run failed: {}", e.toString());
        }
    }
}

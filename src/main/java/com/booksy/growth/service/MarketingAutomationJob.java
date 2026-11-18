package com.booksy.growth.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * FG-W2-08: hourly tick; each salon is processed once a day, at 09:00 in its own time zone
 * (the per-salon last_run_date makes the extra ticks no-ops). The campaigns it queues are
 * delivered, throttled and consent-checked by {@link MarketingCampaignDispatcher}.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MarketingAutomationJob {

    private final MarketingAutomationService automation;

    @Scheduled(cron = "${marketing.automation.cron:0 10 * * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "marketingAutomation", lockAtMostFor = "PT30M", lockAtLeastFor = "PT1M")
    public void run() {
        try {
            automation.runDue();
        } catch (Exception e) {
            log.error("Marketing automation run failed: {}", e.toString());
        }
    }
}

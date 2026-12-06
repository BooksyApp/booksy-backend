package com.booksy.platform.analytics.v2;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Nightly 00:20 Baku: writes the metric_daily snapshot of the new day. Also writes today's snapshot once at startup when the day has none. */
@Component
public class MetricDailyJob {

    private static final Logger log = LoggerFactory.getLogger(MetricDailyJob.class);

    private final MetricDailyService service;
    private final boolean enabled;

    public MetricDailyJob(MetricDailyService service, @Value("${analytics.snapshot.enabled:true}") boolean enabled) {
        this.service = service;
        this.enabled = enabled;
    }

    @Scheduled(cron = "0 20 0 * * *", zone = "Asia/Baku")
    @SchedulerLock(name = "metricDailySnapshot", lockAtMostFor = "PT15M", lockAtLeastFor = "PT2M")
    public void nightly() {
        if (!enabled) return;
        run();
    }

    /** Never fails startup: a missing table or a slow query only logs. */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        if (!enabled) return;
        try {
            if (!service.hasSnapshot(V2Window.today())) run();
        } catch (RuntimeException e) {
            log.warn("metric_daily startup snapshot skipped: {}", e.toString());
        }
    }

    void run() {
        try {
            int n = service.snapshot(V2Window.today());
            log.info("metric_daily snapshot written: {} metrics", n);
        } catch (RuntimeException e) {
            log.warn("metric_daily snapshot failed: {}", e.toString());
        }
    }
}

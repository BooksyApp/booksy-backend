package com.booksy.catalog.stock;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * FG-W5-03: once a day, tells each salon owner which products are at or below their low-stock
 * level. One email per salon, and none on a day when nothing is low.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class LowStockDigest {

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;

    @Scheduled(cron = "0 30 9 * * *")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "lowStockDigest", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void sendDigests() {
        try {
            List<Map<String, Object>> salons = jdbc.queryForList(
                    "SELECT DISTINCT b.id AS business_id, b.name AS salon_name, u.email AS owner_email "
                    + "FROM products p JOIN businesses b ON b.id = p.business_id JOIN users u ON u.id = b.owner_id "
                    + "WHERE p.is_active AND p.quantity_on_hand <= p.low_stock_threshold");
            for (Map<String, Object> salon : salons) {
                long businessId = ((Number) salon.get("business_id")).longValue();
                try {
                    List<String> products = jdbc.queryForList(
                            "SELECT name FROM products WHERE business_id = ? AND is_active "
                            + "AND quantity_on_hand <= low_stock_threshold ORDER BY name", String.class, businessId);
                    messages.sendLowStockDigest((String) salon.get("owner_email"), businessId,
                            (String) salon.get("salon_name"), products);
                } catch (Exception e) {
                    log.warn("Could not send low-stock digest for business {}: {}", businessId, e.toString());
                }
            }
        } catch (Exception e) {
            log.warn("Could not sweep low-stock digests: {}", e.toString());
        }
    }
}

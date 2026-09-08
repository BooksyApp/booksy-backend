package com.booksy.booking.service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Marks a booking as a no-show when its slot has passed and nobody paid for it.
 *
 * Somebody has to close the day. Left alone, an appointment nobody turned up for stays
 * CONFIRMED for ever: it counts as a completed visit in the client's history, it stamps
 * their loyalty card, and the salon's own numbers say the chair was busy. The salon can
 * still correct it by hand — this only decides the ones nobody touched.
 *
 * The grace period is deliberate. A client running ten minutes late is not a no-show, and
 * a till rung up after the appointment ended is a normal salon. Both are covered by
 * waiting {@code booking.no-show-grace-minutes} past the end of the slot.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NoShowSweeper {

    private final JdbcTemplate jdbc;

    @Value("${booking.no-show-grace-minutes:15}")
    private int graceMinutes;

    @Value("${booking.no-show-sweep-enabled:true}")
    private boolean enabled;

    @Scheduled(cron = "${booking.no-show-sweep-cron:0 */5 * * * *}")
    @Transactional
    public void sweep() {
        if (!enabled) return;
        try {
            // Per business, because "15 minutes ago" is 15 minutes ago where the salon is.
            // A single server-clock comparison marked salons in other zones hours early.
            List<Map<String, Object>> businesses = jdbc.queryForList(
                    "SELECT id, COALESCE(timezone, 'Europe/Warsaw') AS tz FROM businesses");
            int marked = 0;
            for (Map<String, Object> business : businesses) {
                long businessId = ((Number) business.get("id")).longValue();
                ZoneId zone;
                try {
                    zone = ZoneId.of(String.valueOf(business.get("tz")));
                } catch (Exception e) {
                    zone = ZoneId.of("Europe/Warsaw");
                }
                LocalDateTime cutoff = LocalDateTime.now(zone).minusMinutes(graceMinutes);

                marked += jdbc.update(
                        "UPDATE appointments SET status = 'NO_SHOW', updated_at = now() "
                        + "WHERE business_id = ? "
                        + "  AND status IN ('PENDING', 'CONFIRMED') "
                        // Paid is proof they came, whatever the status says.
                        + "  AND COALESCE(payment_status, 'PENDING') NOT IN ('PAID', 'WAIVED') "
                        + "  AND NOT EXISTS (SELECT 1 FROM sales s WHERE s.appointment_id = appointments.id) "
                        + "  AND (appointment_date + end_time) < ?",
                        businessId, cutoff);
            }
            if (marked > 0) {
                log.info("Auto no-show: marked {} appointments that ended over {} minutes ago unpaid",
                        marked, graceMinutes);
            }
        } catch (Exception e) {
            // A sweep that fails must not take the scheduler down with it.
            log.warn("No-show sweep failed: {}", e.toString());
        }
    }
}

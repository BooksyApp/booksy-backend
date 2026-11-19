package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W4-06: a salon's peak-hour surcharge on a service (table service_peak_rules, V178).
 *
 * Each service has its own rules: a weekday, a clock window and a percent (1-30). A slot inside a
 * rule costs the service price plus that percent, rounded to whole units like the salon's offers.
 * Overlapping rules use the largest percent. Customer bookings only: the salon's own bookings and
 * till sales keep the base price.
 */
public final class PeakPricing {

    public static final int MAX_PERCENT = 30;
    public static final int MAX_RULES = 14;

    /** One rule as the hub edits it. weekday is ISO (1 = Monday ... 7 = Sunday). */
    public record Rule(Integer weekday, LocalTime startTime, LocalTime endTime, BigDecimal percent) {}

    private PeakPricing() {}

    /** The largest peak percent that covers {@code slot} for this service, or null when none does. */
    public static BigDecimal percentAt(JdbcTemplate jdbc, long businessId, long serviceId, LocalDateTime slot) {
        BigDecimal best = null;
        for (Rule r : rules(jdbc, businessId, serviceId)) {
            if (!covers(r, slot)) continue;
            if (best == null || r.percent().compareTo(best) > 0) best = r.percent();
        }
        return best;
    }

    /** The largest percent of any rule for this service, or null when the service has no peak rules. */
    public static BigDecimal maxPercent(JdbcTemplate jdbc, long businessId, long serviceId) {
        BigDecimal best = null;
        for (Rule r : rules(jdbc, businessId, serviceId)) {
            if (best == null || r.percent().compareTo(best) > 0) best = r.percent();
        }
        return best;
    }

    /** {@code price} plus {@code percent}, rounded to whole units (HALF_UP). */
    public static BigDecimal surcharge(BigDecimal price, BigDecimal percent) {
        return price.multiply(BigDecimal.valueOf(100).add(percent))
                .divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP);
    }

    static boolean covers(Rule r, LocalDateTime slot) {
        LocalTime t = slot.toLocalTime();
        return slot.getDayOfWeek().getValue() == r.weekday()
                && !t.isBefore(r.startTime()) && t.isBefore(r.endTime());
    }

    public static List<Rule> rules(JdbcTemplate jdbc, long businessId, long serviceId) {
        return jdbc.query(
                "SELECT weekday, start_time, end_time, percent FROM service_peak_rules "
                + "WHERE business_id = ? AND service_id = ? ORDER BY id",
                (rs, n) -> new Rule(rs.getInt(1), rs.getObject(2, LocalTime.class),
                        rs.getObject(3, LocalTime.class), rs.getBigDecimal(4)),
                businessId, serviceId);
    }

    /**
     * Replaces the service's peak rules. Validated first, and the service must belong to the
     * business; nothing is written if any row is wrong.
     */
    public static void replace(JdbcTemplate jdbc, long businessId, long serviceId, List<Rule> rules) {
        Integer owned = jdbc.queryForObject(
                "SELECT count(*) FROM services WHERE id = ? AND business_id = ?", Integer.class,
                serviceId, businessId);
        if (owned == null || owned == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Service not found");
        }
        List<Rule> list = rules == null ? List.of() : rules;
        if (list.size() > MAX_RULES) throw bad("At most " + MAX_RULES + " peak rules per service");
        List<Rule> normal = new ArrayList<>();
        for (Rule r : list) normal.add(validate(r));
        jdbc.update("DELETE FROM service_peak_rules WHERE business_id = ? AND service_id = ?", businessId, serviceId);
        for (Rule r : normal) {
            jdbc.update(
                    "INSERT INTO service_peak_rules (business_id, service_id, weekday, start_time, end_time, percent) "
                    + "VALUES (?, ?, ?, ?, ?, ?)",
                    businessId, serviceId, r.weekday(), r.startTime(), r.endTime(), r.percent());
        }
    }

    private static Rule validate(Rule r) {
        if (r == null) throw bad("Rule is required");
        if (r.weekday() == null || r.weekday() < 1 || r.weekday() > 7) throw bad("Weekday must be 1 to 7");
        if (r.startTime() == null || r.endTime() == null || !r.startTime().isBefore(r.endTime())) {
            throw bad("The window must start before it ends");
        }
        if (r.percent() == null || r.percent().compareTo(BigDecimal.ONE) < 0
                || r.percent().compareTo(BigDecimal.valueOf(MAX_PERCENT)) > 0) {
            throw bad("Percent must be between 1 and " + MAX_PERCENT);
        }
        return new Rule(r.weekday(), r.startTime(), r.endTime(), r.percent().setScale(1, RoundingMode.HALF_UP));
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

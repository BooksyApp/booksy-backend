package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W2-09: a salon's quiet-hour and last-minute offers (table slot_discounts, V164). A slot is
 * priced with the best offer that covers it; the caller keeps whichever price is lower, the
 * service discount or this one, so the two never stack. Customer bookings only: a booking the
 * salon makes itself is priced as before.
 */
public final class SlotDiscounts {

    public static final String QUIET = "QUIET";
    public static final String LAST_MINUTE = "LAST_MINUTE";
    public static final int DEFAULT_LAST_MINUTE_HOURS = 3;
    public static final int MAX_RULES = 30;

    /**
     * One offer as the hub edits it. weekday is ISO (1 = Monday ... 7 = Sunday) and is used for
     * QUIET only; hoursAhead is used for LAST_MINUTE only.
     */
    public record Rule(String kind, Integer weekday, LocalTime startTime, LocalTime endTime,
            Integer hoursAhead, BigDecimal percent) {}

    private SlotDiscounts() {}

    /** The best percent of an active offer that covers a slot starting at {@code slot}, or null. */
    public static BigDecimal bestPercent(JdbcTemplate jdbc, long businessId, LocalDateTime slot, LocalDateTime now) {
        BigDecimal best = null;
        for (Rule r : rules(jdbc, businessId)) {
            if (!covers(r, slot, now)) continue;
            if (best == null || r.percent().compareTo(best) > 0) best = r.percent();
        }
        return best;
    }

    static boolean covers(Rule r, LocalDateTime slot, LocalDateTime now) {
        if (QUIET.equals(r.kind())) {
            LocalTime t = slot.toLocalTime();
            return slot.getDayOfWeek().getValue() == r.weekday()
                    && !t.isBefore(r.startTime()) && t.isBefore(r.endTime());
        }
        // LAST_MINUTE: a slot today, starting after now and within the window.
        int hours = r.hoursAhead() == null ? DEFAULT_LAST_MINUTE_HOURS : r.hoursAhead();
        return slot.toLocalDate().equals(now.toLocalDate())
                && slot.isAfter(now) && !slot.isAfter(now.plusHours(hours));
    }

    public static List<Rule> rules(JdbcTemplate jdbc, long businessId) {
        return jdbc.query(
                "SELECT kind, weekday, start_time, end_time, hours_ahead, percent FROM slot_discounts "
                + "WHERE business_id = ? AND active ORDER BY id",
                (rs, n) -> new Rule(rs.getString(1), intOrNull(rs.getObject(2)),
                        rs.getObject(3, LocalTime.class), rs.getObject(4, LocalTime.class),
                        intOrNull(rs.getObject(5)), rs.getBigDecimal(6)),
                businessId);
    }

    /** Replaces the salon's offers with {@code rules}. Validated first; nothing is written if any row is wrong. */
    public static void replace(JdbcTemplate jdbc, long businessId, List<Rule> rules) {
        List<Rule> list = rules == null ? List.of() : rules;
        if (list.size() > MAX_RULES) throw bad("At most " + MAX_RULES + " offers");
        for (Rule r : list) validate(r);
        jdbc.update("DELETE FROM slot_discounts WHERE business_id = ?", businessId);
        for (Rule r : list) {
            Integer hours = QUIET.equals(r.kind()) ? null
                    : (r.hoursAhead() == null ? DEFAULT_LAST_MINUTE_HOURS : r.hoursAhead());
            jdbc.update(
                    "INSERT INTO slot_discounts (business_id, kind, weekday, start_time, end_time, hours_ahead, percent, active) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, true)",
                    businessId, r.kind(), QUIET.equals(r.kind()) ? r.weekday() : null,
                    QUIET.equals(r.kind()) ? r.startTime() : null, QUIET.equals(r.kind()) ? r.endTime() : null,
                    hours, r.percent());
        }
    }

    /**
     * The offers that apply today in each salon's own zone, best first, for the marketplace's
     * "Bu gün endirimli" rail. One entry per salon: its best offer that applies today.
     */
    public static List<Map<String, Object>> today(JdbcTemplate jdbc) {
        List<Map<String, Object>> salons = jdbc.queryForList(
                "SELECT DISTINCT b.id, b.public_id, b.name FROM slot_discounts d "
                + "JOIN businesses b ON b.id = d.business_id WHERE d.active");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> salon : salons) {
            long id = ((Number) salon.get("id")).longValue();
            LocalDateTime now = LocalDateTime.now(SalonClock.zoneOf(jdbc, id));
            Rule best = null;
            for (Rule r : rules(jdbc, id)) {
                boolean today = QUIET.equals(r.kind())
                        ? now.getDayOfWeek().getValue() == r.weekday()
                        : true;
                if (!today) continue;
                if (best == null || r.percent().compareTo(best.percent()) > 0) best = r;
            }
            if (best == null) continue;
            out.add(Map.of(
                    "publicId", String.valueOf(salon.get("public_id")),
                    "name", String.valueOf(salon.get("name")),
                    "kind", best.kind(),
                    "percent", best.percent(),
                    "from", best.startTime() == null ? "" : best.startTime().toString(),
                    "to", best.endTime() == null ? "" : best.endTime().toString()));
        }
        out.sort((a, b) -> ((BigDecimal) b.get("percent")).compareTo((BigDecimal) a.get("percent")));
        return out.size() > 12 ? out.subList(0, 12) : out;
    }

    private static void validate(Rule r) {
        if (r == null || r.kind() == null) throw bad("Offer kind is required");
        if (r.percent() == null || r.percent().compareTo(BigDecimal.ONE) < 0 || r.percent().compareTo(BigDecimal.valueOf(90)) > 0) {
            throw bad("Percent must be between 1 and 90");
        }
        if (QUIET.equals(r.kind())) {
            if (r.weekday() == null || r.weekday() < 1 || r.weekday() > 7) throw bad("Weekday must be 1 to 7");
            if (r.startTime() == null || r.endTime() == null || !r.startTime().isBefore(r.endTime())) {
                throw bad("The window must start before it ends");
            }
        } else if (LAST_MINUTE.equals(r.kind())) {
            int hours = r.hoursAhead() == null ? DEFAULT_LAST_MINUTE_HOURS : r.hoursAhead();
            if (hours < 1 || hours > 72) throw bad("Hours ahead must be 1 to 72");
        } else {
            throw bad("Offer kind must be QUIET or LAST_MINUTE");
        }
    }

    private static Integer intOrNull(Object v) {
        return v == null ? null : ((Number) v).intValue();
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

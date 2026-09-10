package com.booksy.staff.rota;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Who is working, and when.
 *
 * <p>Shifts have had a table and an endpoint for one date at a time. What nobody could
 * answer was "who is working Thursday", because answering it meant seven requests and
 * because a shift, a default working pattern, a day off and a lunch break are four
 * different tables that nothing ever read together.
 *
 * <p>This is that one read, plus the two writes a manager needs: put somebody on, take
 * somebody off.
 */
@Service
public class RotaService {

    private final JdbcTemplate jdbc;

    public RotaService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * A week, per person, per day.
     *
     * <p>Each day resolves in the order a manager thinks about it: a shift for that exact
     * date wins, otherwise the person's usual hours for that weekday, and approved time
     * off overrides both. Recurring blocks are attached rather than subtracted — lunch
     * does not make somebody not-working, it makes them unavailable for an hour.
     */
    public Map<String, Object> week(long businessId, LocalDate weekStart) {
        LocalDate weekEnd = weekStart.plusDays(6);

        List<Map<String, Object>> people = jdbc.queryForList(
                "SELECT id, name, position, hourly_rate FROM staff WHERE business_id = ? "
                + "AND COALESCE(is_active, TRUE) ORDER BY name", businessId);

        List<Map<String, Object>> shifts = jdbc.queryForList(
                "SELECT staff_id, shift_date, start_time, end_time, notes FROM shifts "
                + "WHERE business_id = ? AND shift_date BETWEEN ? AND ?", businessId, weekStart, weekEnd);

        List<Map<String, Object>> timeOff = jdbc.queryForList(
                "SELECT staff_id, start_date, end_date, reason, is_approved FROM time_off "
                + "WHERE business_id = ? AND start_date <= ? AND end_date >= ?",
                businessId, weekEnd, weekStart);

        List<Map<String, Object>> blocks = jdbc.queryForList(
                "SELECT staff_id, label, day_of_week, start_time, end_time FROM recurring_blocks "
                + "WHERE business_id = ? AND is_active AND valid_from <= ? "
                + "AND (valid_to IS NULL OR valid_to >= ?)", businessId, weekEnd, weekStart);

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> person : people) {
            long staffId = ((Number) person.get("id")).longValue();
            List<Map<String, Object>> days = new ArrayList<>();

            for (int offset = 0; offset < 7; offset++) {
                LocalDate date = weekStart.plusDays(offset);
                int isoDay = date.getDayOfWeek().getValue();

                Map<String, Object> day = new LinkedHashMap<>();
                day.put("date", date);
                day.put("dayOfWeek", isoDay);

                Map<String, Object> off = timeOff.stream()
                        .filter(t -> matches(t.get("staff_id"), staffId))
                        .filter(t -> covers(t, date))
                        .findFirst().orElse(null);
                if (off != null) {
                    // A request still waiting on a manager is not the same as a day off:
                    // the rota has to show it as provisional or the manager plans around
                    // an absence they have not agreed to.
                    day.put("state", Boolean.TRUE.equals(off.get("is_approved"))
                            ? "TIME_OFF" : "TIME_OFF_PENDING");
                    day.put("reason", off.get("reason"));
                    days.add(day);
                    continue;
                }

                Map<String, Object> shift = shifts.stream()
                        .filter(sh -> matches(sh.get("staff_id"), staffId))
                        .filter(sh -> date.equals(toDate(sh.get("shift_date"))))
                        .findFirst().orElse(null);
                if (shift != null) {
                    day.put("state", "SHIFT");
                    day.put("start", shift.get("start_time"));
                    day.put("end", shift.get("end_time"));
                    day.put("notes", shift.get("notes"));
                } else {
                    // No shift row means the person's usual hours for that weekday, which
                    // is how most salons actually run: exceptions are written down, the
                    // normal week is not.
                    Map<String, Object> usual = usualHours(staffId, isoDay);
                    if (usual != null) {
                        day.put("state", "USUAL");
                        day.put("start", usual.get("start_time"));
                        day.put("end", usual.get("end_time"));
                    } else {
                        day.put("state", "OFF");
                    }
                }

                List<Map<String, Object>> dayBlocks = blocks.stream()
                        .filter(b -> b.get("staff_id") == null || matches(b.get("staff_id"), staffId))
                        .filter(b -> ((Number) b.get("day_of_week")).intValue() == isoDay)
                        .map(b -> {
                            Map<String, Object> out = new LinkedHashMap<>();
                            out.put("label", b.get("label"));
                            out.put("start", b.get("start_time"));
                            out.put("end", b.get("end_time"));
                            return out;
                        })
                        .toList();
                if (!dayBlocks.isEmpty()) {
                    day.put("blocks", dayBlocks);
                }

                days.add(day);
            }

            Map<String, Object> row = new LinkedHashMap<>(person);
            row.put("days", days);
            rows.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("weekStart", weekStart);
        out.put("weekEnd", weekEnd);
        out.put("staff", rows);
        return out;
    }

    /** Put somebody on for a date, or move the shift they already have. */
    @Transactional
    public Map<String, Object> setShift(long businessId, long staffId, LocalDate date,
                                        String start, String end, String notes) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id FROM shifts WHERE business_id = ? AND staff_id = ? AND shift_date = ?",
                businessId, staffId, date);
        if (existing.isEmpty()) {
            jdbc.update(
                    "INSERT INTO shifts (business_id, staff_id, shift_date, start_time, end_time, notes) "
                    + "VALUES (?,?,?,?::time,?::time,?)",
                    businessId, staffId, date, start, end, notes);
        } else {
            jdbc.update(
                    "UPDATE shifts SET start_time = ?::time, end_time = ?::time, notes = ? WHERE id = ?",
                    start, end, notes, existing.get(0).get("id"));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("staffId", staffId);
        out.put("date", date);
        out.put("start", start);
        out.put("end", end);
        return out;
    }

    /** Take somebody off a date they were down for. */
    @Transactional
    public void clearShift(long businessId, long staffId, LocalDate date) {
        int rows = jdbc.update("DELETE FROM shifts WHERE business_id = ? AND staff_id = ? AND shift_date = ?",
                businessId, staffId, date);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "There was no shift on that day");
        }
    }

    /**
     * Copy a week onto the next one. A rota is the same week over and over with two
     * changes in it, and typing it out again is why rotas end up on paper.
     */
    @Transactional
    public Map<String, Object> copyWeek(long businessId, LocalDate fromWeekStart, LocalDate toWeekStart) {
        long offset = java.time.temporal.ChronoUnit.DAYS.between(fromWeekStart, toWeekStart);
        jdbc.update("DELETE FROM shifts WHERE business_id = ? AND shift_date BETWEEN ? AND ?",
                businessId, toWeekStart, toWeekStart.plusDays(6));
        int copied = jdbc.update(
                "INSERT INTO shifts (business_id, staff_id, shift_date, start_time, end_time, notes) "
                + "SELECT business_id, staff_id, shift_date + ?::integer, start_time, end_time, notes "
                + "FROM shifts WHERE business_id = ? AND shift_date BETWEEN ? AND ?",
                (int) offset, businessId, fromWeekStart, fromWeekStart.plusDays(6));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("copied", copied);
        out.put("weekStart", toWeekStart);
        return out;
    }

    // ----- recurring blocks -----

    public List<Map<String, Object>> blocks(long businessId) {
        return jdbc.queryForList(
                "SELECT b.id, b.staff_id, s.name AS staff_name, b.label, b.day_of_week, b.start_time, b.end_time, "
                + "b.valid_from, b.valid_to, b.is_active "
                + "FROM recurring_blocks b LEFT JOIN staff s ON s.id = b.staff_id "
                + "WHERE b.business_id = ? ORDER BY b.day_of_week, b.start_time", businessId);
    }

    @Transactional
    public Map<String, Object> addBlock(long businessId, Long staffId, String label, List<Integer> days,
                                        String start, String end, String validFrom, String validTo) {
        if (days == null || days.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Which days?");
        }
        // One row per day rather than a bitmask, so "not on Wednesdays any more" is a
        // delete rather than an edit nobody can see the shape of.
        for (Integer day : days) {
            if (day == null || day < 1 || day > 7) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Days are 1 (Monday) to 7 (Sunday)");
            }
            jdbc.update(
                    "INSERT INTO recurring_blocks (business_id, staff_id, label, day_of_week, start_time, end_time, "
                    + "valid_from, valid_to) VALUES (?,?,?,?,?::time,?::time, COALESCE(?::date, CURRENT_DATE), ?::date)",
                    businessId, staffId, label, day, start, end, validFrom, validTo);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("created", days.size());
        return out;
    }

    @Transactional
    public void removeBlock(long businessId, long blockId) {
        int rows = jdbc.update("DELETE FROM recurring_blocks WHERE id = ? AND business_id = ?", blockId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such block");
        }
    }

    // ----- helpers -----

    /**
     * The staff member's default hours for a weekday.
     *
     * <p>{@code staff_working_hours.day_of_week} is the day's name ('MONDAY'), constrained
     * to that set since V15 — not the ISO number the rest of this class works in.
     */
    private Map<String, Object> usualHours(long staffId, int isoDay) {
        String dayName = java.time.DayOfWeek.of(isoDay).name();
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT start_time, end_time FROM staff_working_hours "
                + "WHERE staff_id = ? AND day_of_week = ? AND COALESCE(is_working, TRUE) LIMIT 1",
                staffId, dayName);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static boolean matches(Object staffIdValue, long staffId) {
        return staffIdValue instanceof Number n && n.longValue() == staffId;
    }

    private static boolean covers(Map<String, Object> timeOff, LocalDate date) {
        LocalDate start = toDate(timeOff.get("start_date"));
        LocalDate end = toDate(timeOff.get("end_date"));
        return start != null && end != null && !date.isBefore(start) && !date.isAfter(end);
    }

    private static LocalDate toDate(Object value) {
        if (value instanceof java.sql.Date d) return d.toLocalDate();
        if (value instanceof LocalDate d) return d;
        return null;
    }
}

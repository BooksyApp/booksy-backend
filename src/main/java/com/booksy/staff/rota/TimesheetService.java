package com.booksy.staff.rota;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Hours worked.
 *
 * <p>Nothing recorded them, so payroll happened in a spreadsheet next to this system and
 * the platform could not tell a stylist who worked six days from one who worked two.
 *
 * <p>Worked minutes are frozen at clock-out rather than derived on read: recomputing them
 * later would silently change a number somebody has already been paid on, and a manager
 * fixing a forgotten clock-out has to be visible as a correction rather than as the truth.
 */
@Service
public class TimesheetService {

    private final JdbcTemplate jdbc;

    public TimesheetService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Who is clocked in right now. The front desk's question, and the payroll check. */
    public List<Map<String, Object>> open(long businessId) {
        return jdbc.queryForList(
                "SELECT e.id, e.staff_id, s.name AS staff_name, e.clock_in, e.work_date, e.break_minutes "
                + "FROM time_entries e LEFT JOIN staff s ON s.id = e.staff_id "
                + "WHERE e.business_id = ? AND e.clock_out IS NULL ORDER BY e.clock_in", businessId);
    }

    @Transactional
    public Map<String, Object> clockIn(long businessId, long staffId) {
        Integer already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM time_entries WHERE business_id = ? AND staff_id = ? AND clock_out IS NULL",
                Integer.class, businessId, staffId);
        if (already != null && already > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "They are already clocked in");
        }
        Long id = jdbc.queryForObject(
                "INSERT INTO time_entries (business_id, staff_id, work_date, clock_in) "
                + "VALUES (?,?,CURRENT_DATE,NOW()) RETURNING id",
                Long.class, businessId, staffId);
        return jdbc.queryForMap("SELECT * FROM time_entries WHERE id = ?", id);
    }

    @Transactional
    public Map<String, Object> clockOut(long businessId, long staffId, int breakMinutes) {
        Map<String, Object> entry;
        try {
            entry = jdbc.queryForMap(
                    "SELECT id, clock_in FROM time_entries WHERE business_id = ? AND staff_id = ? "
                    + "AND clock_out IS NULL ORDER BY clock_in DESC LIMIT 1", businessId, staffId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "They are not clocked in");
        }
        long id = ((Number) entry.get("id")).longValue();
        LocalDateTime in = toDateTime(entry.get("clock_in"));
        int worked = Math.max(0, (int) Duration.between(in, LocalDateTime.now()).toMinutes() - Math.max(0, breakMinutes));

        jdbc.update("UPDATE time_entries SET clock_out = NOW(), break_minutes = ?, worked_minutes = ? WHERE id = ?",
                Math.max(0, breakMinutes), worked, id);
        return jdbc.queryForMap("SELECT * FROM time_entries WHERE id = ?", id);
    }

    /**
     * A manager fixing a shift somebody forgot to close. Stamped as an edit, because a
     * timesheet nobody can tell has been edited is not evidence of anything.
     */
    @Transactional
    public Map<String, Object> correct(long businessId, long entryId, String clockIn, String clockOut,
                                       Integer breakMinutes, String note, Long editorId) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM time_entries WHERE id = ? AND business_id = ?",
                Integer.class, entryId, businessId);
        if (exists == null || exists == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such timesheet entry");
        }
        jdbc.update(
                "UPDATE time_entries SET "
                + "clock_in = COALESCE(?::timestamp, clock_in), "
                + "clock_out = COALESCE(?::timestamp, clock_out), "
                + "break_minutes = COALESCE(?, break_minutes), "
                + "note = COALESCE(?, note), edited_by = ?, edited_at = NOW() WHERE id = ?",
                clockIn, clockOut, breakMinutes, note, editorId, entryId);
        // Re-derive from whatever the timestamps now say, so a correction actually corrects.
        jdbc.update(
                "UPDATE time_entries SET worked_minutes = GREATEST(0, "
                + "  CAST(EXTRACT(EPOCH FROM (clock_out - clock_in)) / 60 AS INTEGER) - COALESCE(break_minutes, 0)) "
                + "WHERE id = ? AND clock_out IS NOT NULL", entryId);
        return jdbc.queryForMap("SELECT * FROM time_entries WHERE id = ?", entryId);
    }

    /** The timesheet a manager signs off: hours per person over a period, with the rows behind them. */
    public Map<String, Object> summary(long businessId, LocalDate from, LocalDate to) {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("byStaff", jdbc.queryForList(
                "SELECT e.staff_id, s.name AS staff_name, s.hourly_rate, "
                + "COUNT(*) FILTER (WHERE e.clock_out IS NOT NULL) AS shifts, "
                + "COALESCE(SUM(e.worked_minutes), 0) AS minutes, "
                + "ROUND(COALESCE(SUM(e.worked_minutes), 0) / 60.0, 2) AS hours, "
                + "ROUND(COALESCE(SUM(e.worked_minutes), 0) / 60.0 * COALESCE(s.hourly_rate, 0), 2) AS pay "
                + "FROM time_entries e LEFT JOIN staff s ON s.id = e.staff_id "
                + "WHERE e.business_id = ? AND e.work_date BETWEEN ? AND ? "
                + "GROUP BY e.staff_id, s.name, s.hourly_rate ORDER BY s.name",
                businessId, from, to));

        out.put("entries", jdbc.queryForList(
                "SELECT e.id, e.staff_id, s.name AS staff_name, e.work_date, e.clock_in, e.clock_out, "
                + "e.break_minutes, e.worked_minutes, e.note, e.edited_at "
                + "FROM time_entries e LEFT JOIN staff s ON s.id = e.staff_id "
                + "WHERE e.business_id = ? AND e.work_date BETWEEN ? AND ? "
                + "ORDER BY e.work_date DESC, e.clock_in DESC LIMIT 500",
                businessId, from, to));

        return out;
    }

    /** Hours per person for a window, in minutes. Payroll's input. */
    Map<Long, Integer> minutesByStaff(long businessId, LocalDate from, LocalDate to) {
        Map<Long, Integer> out = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT staff_id, COALESCE(SUM(worked_minutes), 0) AS minutes FROM time_entries "
                + "WHERE business_id = ? AND work_date BETWEEN ? AND ? GROUP BY staff_id",
                businessId, from, to)) {
            out.put(((Number) row.get("staff_id")).longValue(), ((Number) row.get("minutes")).intValue());
        }
        return out;
    }

    static BigDecimal hoursOf(int minutes) {
        return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP);
    }

    private static LocalDateTime toDateTime(Object value) {
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime();
        if (value instanceof LocalDateTime dt) return dt;
        return LocalDateTime.now();
    }
}

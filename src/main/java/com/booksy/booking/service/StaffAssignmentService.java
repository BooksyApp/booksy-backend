package com.booksy.booking.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Who gets a "no preference" booking. The salon picks the rule (businesses.staff_assignment_mode):
 * FAIR_EARNINGS (default) gives it to the master with the least booked revenue in the booking
 * date's week (Mon-Sun, future confirmed bookings included); ties go to fewer bookings that day,
 * then the master who was auto-assigned longest ago. ROUND_ROBIN: longest since an automatic
 * assignment. PRIORITY: the salon's own order (staff.assignment_priority).
 */
@Service
public class StaffAssignmentService {

    public enum Mode { FAIR_EARNINGS, ROUND_ROBIN, PRIORITY;
        public static Mode parse(String s) {
            try { return s == null ? FAIR_EARNINGS : valueOf(s); } catch (IllegalArgumentException e) { return FAIR_EARNINGS; }
        }
    }

    /** What the ranking looks at, per candidate. */
    public record Row(long staffId, double earnings, int dayCount, LocalDateTime lastAssigned, Integer priority) {}

    private final JdbcTemplate jdbc;

    public StaffAssignmentService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Mode modeOf(long businessId) {
        List<String> r = jdbc.queryForList(
                "SELECT staff_assignment_mode FROM businesses WHERE id = ?", String.class, businessId);
        return Mode.parse(r.isEmpty() ? null : r.get(0));
    }

    /** Candidates, best first, by the salon's rule. */
    public List<Long> rank(long businessId, LocalDate date, Collection<Long> staffIds) {
        if (staffIds.size() <= 1) return new ArrayList<>(staffIds);
        Mode mode = modeOf(businessId);
        LocalDate monday = date.with(DayOfWeek.MONDAY);
        LocalDate sunday = monday.plusDays(6);
        String in = String.join(",", java.util.Collections.nCopies(staffIds.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(monday); args.add(sunday); args.add(date);
        args.addAll(staffIds);
        List<Row> rows = jdbc.query(
                "SELECT s.id, s.assignment_priority, "
                + "COALESCE((SELECT SUM(a.price) FROM appointments a WHERE a.staff_id = s.id "
                + "  AND a.appointment_date BETWEEN ? AND ? AND a.status <> 'CANCELLED'), 0) AS earnings, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.staff_id = s.id "
                + "  AND a.appointment_date = ? AND a.status <> 'CANCELLED') AS day_count, "
                + "(SELECT MAX(a.created_at) FROM appointments a WHERE a.staff_id = s.id AND a.staff_auto_assigned) AS last_assigned "
                + "FROM staff s WHERE s.id IN (" + in + ")",
                (rs, n) -> new Row(rs.getLong("id"), rs.getDouble("earnings"), rs.getInt("day_count"),
                        rs.getTimestamp("last_assigned") == null ? null : rs.getTimestamp("last_assigned").toLocalDateTime(),
                        (Integer) rs.getObject("assignment_priority")),
                args.toArray());
        return order(mode, rows);
    }

    /** Pure ordering, so the rules are testable without a database. */
    public static List<Long> order(Mode mode, List<Row> rows) {
        Comparator<Row> lastAssigned = Comparator.comparing(Row::lastAssigned,
                Comparator.nullsFirst(Comparator.naturalOrder()));
        Comparator<Row> cmp = switch (mode) {
            case FAIR_EARNINGS -> Comparator.comparingDouble(Row::earnings)
                    .thenComparingInt(Row::dayCount).thenComparing(lastAssigned);
            case ROUND_ROBIN -> lastAssigned.thenComparingInt(Row::dayCount);
            case PRIORITY -> Comparator.comparing(Row::priority, Comparator.nullsLast(Comparator.naturalOrder()));
        };
        return rows.stream().sorted(cmp.thenComparingLong(Row::staffId)).map(Row::staffId).toList();
    }
}

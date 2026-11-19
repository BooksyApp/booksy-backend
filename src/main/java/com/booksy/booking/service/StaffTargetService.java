package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W5-01: monthly revenue and bookings targets per team member, and how the month is going.
 * "Actual" counts what the AnalyticsService staff table counts: non-cancelled bookings and
 * their price, by appointment date.
 */
@Service
@RequiredArgsConstructor
public class StaffTargetService {

    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> progress(long businessId, YearMonth month) {
        return jdbc.queryForList(
                "SELECT s.id AS \"staffId\", s.name AS \"staffName\", "
                + "COALESCE(t.revenue_target, 0) AS \"revenueTarget\", COALESCE(t.bookings_target, 0) AS \"bookingsTarget\", "
                + "COALESCE(SUM(a.price) FILTER (WHERE a.status <> 'CANCELLED'), 0) AS \"revenueActual\", "
                + "COUNT(a.id) FILTER (WHERE a.status <> 'CANCELLED') AS \"bookingsActual\" "
                + "FROM staff s "
                + "LEFT JOIN staff_monthly_targets t ON t.staff_id = s.id AND t.business_id = s.business_id AND t.month = ? "
                + "LEFT JOIN appointments a ON a.staff_id = s.id AND a.business_id = s.business_id "
                + "AND a.appointment_date >= ? AND a.appointment_date < ? "
                + "WHERE s.business_id = ? AND s.is_active = TRUE "
                + "GROUP BY s.id, s.name, t.revenue_target, t.bookings_target ORDER BY s.name",
                month.atDay(1), month.atDay(1), month.plusMonths(1).atDay(1), businessId);
    }

    @Transactional
    public void set(long businessId, long staffId, YearMonth month, BigDecimal revenueTarget, int bookingsTarget) {
        Integer found = jdbc.queryForObject(
                "SELECT COUNT(*) FROM staff WHERE id = ? AND business_id = ?", Integer.class, staffId, businessId);
        if (found == null || found == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff not found");
        }
        BigDecimal revenue = revenueTarget == null ? BigDecimal.ZERO : revenueTarget;
        if (revenue.signum() < 0 || revenue.compareTo(new BigDecimal("99999999")) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The revenue target is out of range");
        }
        if (bookingsTarget < 0 || bookingsTarget > 100000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The bookings target is out of range");
        }
        jdbc.update(
                "INSERT INTO staff_monthly_targets (business_id, staff_id, month, revenue_target, bookings_target) "
                + "VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (business_id, staff_id, month) DO UPDATE SET "
                + "revenue_target = EXCLUDED.revenue_target, bookings_target = EXCLUDED.bookings_target, updated_at = NOW()",
                businessId, staffId, month.atDay(1), revenue.setScale(2), bookingsTarget);
    }
}

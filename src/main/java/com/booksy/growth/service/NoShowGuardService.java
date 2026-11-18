package com.booksy.growth.service;

import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * #307: a client with too many recent no-shows at a business loses online booking.
 *
 * v1 policy (constants — a business-settings override is a later change): a client
 * (matched by email) is blocked from {@code POST /api/customer/bookings} at a
 * business once they have {@link #THRESHOLD} or more {@code NO_SHOW} appointments
 * there within {@link #WINDOW_DAYS} days.
 */
@Service
public class NoShowGuardService {

    public static final int THRESHOLD = 3;
    public static final int WINDOW_DAYS = 90;

    private final JdbcTemplate jdbc;

    public NoShowGuardService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public int recentNoShowCount(long businessId, String clientEmail) {
        if (clientEmail == null || clientEmail.isBlank()) return 0;
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE business_id = ? AND status = 'NO_SHOW' "
                + "AND LOWER(client_email) = LOWER(?) AND appointment_date >= (CURRENT_DATE - ?::int)",
                Integer.class, businessId, clientEmail, WINDOW_DAYS);
        return n == null ? 0 : n;
    }

    public boolean blocked(long businessId, String clientEmail) {
        return recentNoShowCount(businessId, clientEmail) >= THRESHOLD;
    }

    /** FG-W2-06: the salon itself blocked this client (clients.blocked_at, set with a reason). */
    public boolean salonBlocked(long businessId, String clientEmail) {
        if (clientEmail == null || clientEmail.isBlank()) return false;
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM clients WHERE business_id = ? AND blocked_at IS NOT NULL "
                + "AND LOWER(email) = LOWER(?) AND status NOT IN ('DELETED','ERASED')",
                Integer.class, businessId, clientEmail);
        return n != null && n > 0;
    }

    public Map<String, Object> eligibility(long businessId, String clientEmail) {
        int count = recentNoShowCount(businessId, clientEmail);
        return Map.of(
                "businessId", businessId,
                "noShowCount", count,
                "threshold", THRESHOLD,
                "windowDays", WINDOW_DAYS,
                "blocked", count >= THRESHOLD,
                "salonBlocked", salonBlocked(businessId, clientEmail));
    }
}

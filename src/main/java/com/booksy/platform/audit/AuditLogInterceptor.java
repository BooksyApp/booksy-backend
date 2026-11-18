package com.booksy.platform.audit;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * #297: after a successful (&lt; 400) write to a tenant-scoped {@code /api/**} endpoint,
 * append one {@code audit_log} row. Entity type + id are lifted from the path; the
 * businessId is the first numeric segment when the resource is {@code /api/businesses/{id}}
 * or {@code /api/onboarding/{id}}, the booking's salon for {@code /api/bookings/{id}}, otherwise left null (the row still records who did
 * what to which resource).
 */
@Component
@RequiredArgsConstructor
public class AuditLogInterceptor implements HandlerInterceptor {

    private static final Set<String> METHODS = Set.of("POST", "PUT", "DELETE", "PATCH");

    // /api/{entity}/{maybe-id}/...
    private static final Pattern PATH = Pattern.compile("^/api/([a-z-]+)(?:/(\\d+|[0-9a-fA-F-]{36}))?");

    private static final Set<String> AUDITED = Set.of(
            "bookings", "appointments", "staff", "services", "categories", "addons",
            "clients", "sales", "businesses", "payments", "commission-rules", "commissions",
            "time-off", "shifts", "invitations", "onboarding", "reviews");

    private final AuditLogService audit;
    private final PublicIds publicIds;
    private final JdbcTemplate jdbc;

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        if (!METHODS.contains(req.getMethod()) || res.getStatus() >= 400) {
            return;
        }
        String path = req.getRequestURI();
        Matcher m = PATH.matcher(path);
        if (!m.find() || !AUDITED.contains(m.group(1))) {
            return;
        }
        String entityType = m.group(1);
        String entityId = m.group(2);
        Long businessId = null;
        if (("businesses".equals(entityType) || "onboarding".equals(entityType)) && entityId != null) {
            businessId = businessIdOf(entityId);
        } else if (("bookings".equals(entityType) || "appointments".equals(entityType)) && entityId != null) {
            businessId = businessOfAppointment(entityId);
        }
        Long actor = parseLong(req.getHeader("X-User-Id"));

        audit.record(businessId, actor, req.getMethod(), entityType, entityId, path, res.getStatus(),
                req.getMethod() + " " + entityType + (entityId != null ? " #" + entityId : ""));
    }

    /**
     * UUID phase 2: the hub addresses salons by public id. Long.valueOf(uuid) threw here, so no
     * write under /api/businesses/{uuid}/… was audited (FG-W1-07: timesheet corrections).
     */
    private Long businessIdOf(String ref) {
        Long n = parseLong(ref);
        if (n != null) return n;
        try {
            return publicIds.find(PublicIdKind.BUSINESS, java.util.UUID.fromString(ref)).orElse(null);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The salon a booking belongs to, read from the booking row (numeric or public UUID ref). */
    private Long businessOfAppointment(String ref) {
        Long id = parseLong(ref);
        if (id == null) {
            try {
                id = publicIds.find(PublicIdKind.APPOINTMENT, java.util.UUID.fromString(ref)).orElse(null);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        if (id == null) return null;
        List<Long> rows = jdbc.queryForList("SELECT business_id FROM appointments WHERE id = ?", Long.class, id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static Long parseLong(String s) {
        try {
            return s == null || s.isBlank() ? null : Long.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

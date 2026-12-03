package com.booksy.platform.audit;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** #297: write + read the {@code audit_log} table. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditLogService {

    private final JdbcTemplate jdbc;

    /** Best-effort — an audit write must never break the request that triggered it. */
    public void record(Long businessId, Long actorUserId, String method, String entityType,
            String entityId, String path, int status, String summary) {
        try {
            jdbc.update(
                    "INSERT INTO audit_log (business_id, actor_user_id, method, entity_type, entity_id, path, status, summary) "
                    + "VALUES (?,?,?,?,?,?,?,?)",
                    businessId, actorUserId, method, entityType, entityId, path, status, summary);
        } catch (Exception e) {
            log.warn("audit_log write failed for {} {}: {}", method, path, e.toString());
        }
    }

    public List<Map<String, Object>> forBusiness(long businessId, java.time.LocalDate from,
            java.time.LocalDate to, String entityId, String actor, int limit, int offset) {
        StringBuilder sql = new StringBuilder(
                "SELECT a.id, a.business_id, a.actor_user_id, a.method, a.entity_type, a.entity_id, a.path, a.status, "
                + "a.summary, a.created_at, TRIM(CONCAT_WS(' ', u.first_name, u.last_name)) AS actor_name "
                + "FROM audit_log a LEFT JOIN users u ON u.id = a.actor_user_id WHERE a.business_id = ?");
        List<Object> args = new java.util.ArrayList<>(List.of(businessId));
        if (entityId != null && !entityId.isBlank()) {
            // One entity's history is only for appointments (a booking's own history); the
            // salon-wide log is admin-only (founder rule 2026-12-04).
            sql.append(" AND a.entity_type IN ('bookings', 'appointments') AND a.entity_id = ?");
            args.add(entityId.trim());
        }
        if (actor != null && !actor.isBlank()) {
            // FG-W5-12: search by the actor's name; LIKE wildcards in the input are escaped.
            String pattern = actor.trim().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
            sql.append(" AND TRIM(CONCAT_WS(' ', u.first_name, u.last_name)) ILIKE ?");
            args.add("%" + pattern + "%");
        }
        if (from != null) {
            sql.append(" AND a.created_at >= ?");
            args.add(java.sql.Date.valueOf(from));
        }
        if (to != null) {
            sql.append(" AND a.created_at < ?");
            args.add(java.sql.Date.valueOf(to.plusDays(1)));
        }
        sql.append(" ORDER BY a.created_at DESC LIMIT ? OFFSET ?");
        args.add(Math.min(Math.max(limit, 1), 500));
        args.add(Math.max(offset, 0));
        return jdbc.queryForList(sql.toString(), args.toArray());
    }
}

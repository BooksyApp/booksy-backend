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
            java.time.LocalDate to, int limit, int offset) {
        StringBuilder sql = new StringBuilder(
                "SELECT id, business_id, actor_user_id, method, entity_type, entity_id, path, status, summary, created_at "
                + "FROM audit_log WHERE business_id = ?");
        List<Object> args = new java.util.ArrayList<>(List.of(businessId));
        if (from != null) {
            sql.append(" AND created_at >= ?");
            args.add(java.sql.Date.valueOf(from));
        }
        if (to != null) {
            sql.append(" AND created_at < ?");
            args.add(java.sql.Date.valueOf(to.plusDays(1)));
        }
        sql.append(" ORDER BY created_at DESC LIMIT ? OFFSET ?");
        args.add(Math.min(Math.max(limit, 1), 500));
        args.add(Math.max(offset, 0));
        return jdbc.queryForList(sql.toString(), args.toArray());
    }
}

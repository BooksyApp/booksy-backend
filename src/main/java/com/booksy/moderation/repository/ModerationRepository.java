package com.booksy.moderation.repository;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** SQL for customer blocks and content reports. Every customer-side statement is keyed by the caller's user id. */
@Repository
public class ModerationRepository {

    public static final String SALON = "SALON";
    public static final String USER = "USER";

    private final JdbcTemplate jdbc;

    public ModerationRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Long> userIdByEmail(String email) {
        if (email == null || email.isBlank()) return Optional.empty();
        return Optional.ofNullable(jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, email));
    }

    // ---------------------------------------------------------------- blocks

    /** (target_type, target_id) of every block the customer holds. */
    public List<Map<String, Object>> blockTargets(long userId) {
        return jdbc.queryForList("SELECT target_type, target_id FROM customer_blocks WHERE user_id = ?", userId);
    }

    public boolean salonBlocked(long userId, long businessId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM customer_blocks WHERE user_id = ? AND target_type = 'SALON'"
                + " AND target_id = ?", Integer.class, userId, businessId);
        return n != null && n > 0;
    }

    /** The customer's block list with a display name: salon name, or a review author's first name + initial. */
    public List<Map<String, Object>> blockList(long userId) {
        return jdbc.queryForList("SELECT cb.public_id, cb.target_type, cb.created_at, b.public_id AS salon_id, b.name AS salon_name,"
                + " u.first_name, u.last_name"
                + " FROM customer_blocks cb"
                + " LEFT JOIN businesses b ON cb.target_type = 'SALON' AND b.id = cb.target_id"
                + " LEFT JOIN users u ON cb.target_type = 'USER' AND u.id = cb.target_id"
                + " WHERE cb.user_id = ? ORDER BY cb.created_at DESC, cb.id DESC", userId);
    }

    /** Idempotent: blocking twice keeps the first row. Returns the block's public id. */
    public UUID insertBlock(long userId, String type, long targetId) {
        jdbc.update("INSERT INTO customer_blocks (user_id, target_type, target_id) VALUES (?, ?, ?)"
                + " ON CONFLICT (user_id, target_type, target_id) DO NOTHING", userId, type, targetId);
        return jdbc.queryForObject("SELECT public_id FROM customer_blocks WHERE user_id = ? AND target_type = ? AND target_id = ?",
                UUID.class, userId, type, targetId);
    }

    public int deleteBlock(long userId, UUID blockId) {
        return jdbc.update("DELETE FROM customer_blocks WHERE user_id = ? AND public_id = ?", userId, blockId);
    }

    public int deleteSalonBlock(long userId, long businessId) {
        return jdbc.update("DELETE FROM customer_blocks WHERE user_id = ? AND target_type = 'SALON' AND target_id = ?",
                userId, businessId);
    }

    // ---------------------------------------------------------------- targets (public id -> owner)

    public Optional<Long> businessByPublicId(UUID id) {
        return one("SELECT id FROM businesses WHERE public_id = ?", id);
    }

    public Optional<Long> lookBusiness(UUID id) {
        return one("SELECT business_id FROM looks WHERE public_id = ?", id);
    }

    public Optional<Long> storyBusiness(UUID id) {
        return one("SELECT business_id FROM salon_stories WHERE public_id = ?", id);
    }

    /** The caller's own conversation only: another customer's thread is "not found". */
    public Optional<Long> threadBusiness(long userId, UUID id) {
        return Optional.ofNullable(jdbc.query("SELECT business_id FROM message_threads WHERE public_id = ? AND customer_user_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, id, userId));
    }

    /** business_id and user_id (the author, may be null) of a review. */
    public Optional<Map<String, Object>> review(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT business_id, user_id FROM reviews WHERE public_id = ?", id);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<String> businessName(long businessId) {
        List<String> n = jdbc.queryForList("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
        return n.isEmpty() ? Optional.empty() : Optional.ofNullable(n.get(0));
    }

    // ---------------------------------------------------------------- reports

    /** One open report per customer per target: a repeat updates the reason and note. Returns its public id. */
    public UUID upsertReport(long reporter, String type, String ref, Long businessId, Long authorUserId, String reason, String note) {
        return jdbc.queryForObject("INSERT INTO content_reports (reporter_user_id, target_type, target_ref, business_id, author_user_id, reason, note)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)"
                + " ON CONFLICT (reporter_user_id, target_type, target_ref) WHERE status = 'OPEN'"
                + " DO UPDATE SET reason = EXCLUDED.reason, note = EXCLUDED.note, created_at = NOW()"
                + " RETURNING public_id", UUID.class, reporter, type, ref, businessId, authorUserId, reason, note);
    }

    public int reportsSince(long reporter, int hours) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM content_reports WHERE reporter_user_id = ?"
                + " AND created_at > NOW() - make_interval(hours => ?)", Integer.class, reporter, hours);
        return n == null ? 0 : n;
    }

    public List<Map<String, Object>> adminReports(String status, int limit) {
        return jdbc.queryForList("SELECT r.public_id, r.target_type, r.target_ref, r.reason, r.note, r.status, r.resolution,"
                + " r.resolved_by, r.resolved_at, r.created_at, ru.email AS reporter_email, b.public_id AS salon_id, b.name AS salon_name,"
                + " au.email AS author_email, au.first_name AS author_first_name"
                + " FROM content_reports r"
                + " LEFT JOIN users ru ON ru.id = r.reporter_user_id"
                + " LEFT JOIN businesses b ON b.id = r.business_id"
                + " LEFT JOIN users au ON au.id = r.author_user_id"
                + " WHERE (? = 'ALL' OR r.status = ?)"
                + " ORDER BY r.created_at DESC, r.id DESC LIMIT ?", status, status, limit);
    }

    public long openCount() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM content_reports WHERE status = 'OPEN'", Long.class);
        return n == null ? 0 : n;
    }

    public int close(UUID reportId, String by, String resolution) {
        return jdbc.update("UPDATE content_reports SET status = 'CLOSED', resolved_by = ?, resolution = ?, resolved_at = NOW()"
                + " WHERE public_id = ? AND status = 'OPEN'", by, resolution, reportId);
    }

    private Optional<Long> one(String sql, Object arg) {
        return Optional.ofNullable(jdbc.query(sql, rs -> rs.next() ? rs.getLong(1) : null, arg));
    }
}

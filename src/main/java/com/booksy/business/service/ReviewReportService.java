package com.booksy.business.service;

import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The salon's side of a problem review: it may open a case and watch its status, nothing more.
 * Hiding or rejecting is the platform admin's call (ReviewReportAdminService).
 */
@Service
@RequiredArgsConstructor
public class ReviewReportService {

    static final Set<String> REASONS = Set.of("SPAM", "ABUSE", "FAKE", "PERSONAL_DATA", "OTHER");

    private final JdbcTemplate jdbc;

    @Transactional
    public Map<String, Object> open(long businessId, long reviewId, String reason, String comment) {
        String r = reason == null ? "" : reason.trim().toUpperCase(java.util.Locale.ROOT);
        if (!REASONS.contains(r)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown reason");
        }
        if (comment != null && comment.length() > 2000) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Comment is too long");
        }
        List<Long> owner = jdbc.queryForList("SELECT business_id FROM reviews WHERE id = ?", Long.class, reviewId);
        if (owner.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found");
        if (owner.get(0) == null || owner.get(0) != businessId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This review belongs to another business");
        }
        Integer open = jdbc.queryForObject(
                "SELECT COUNT(*) FROM review_reports WHERE review_id = ? AND business_id = ? AND status <> 'CLOSED'",
                Integer.class, reviewId, businessId);
        if (open != null && open > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A case is already open for this review");
        }
        String c = comment == null || comment.isBlank() ? null : comment.trim();
        jdbc.update("INSERT INTO review_reports (review_id, business_id, reason, comment) VALUES (?,?,?,?)",
                reviewId, businessId, r, c);
        return Map.of("status", "OPEN", "reason", r);
    }

    /** Newest case per review for this salon. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> forBusiness(long businessId) {
        return jdbc.queryForList(
                "SELECT DISTINCT ON (rr.review_id) rr.public_id::text AS ref, rv.public_id::text AS review_ref, "
                + "rr.reason, rr.status, rr.resolution, rr.created_at AS \"createdAt\" "
                + "FROM review_reports rr JOIN reviews rv ON rv.id = rr.review_id "
                + "WHERE rr.business_id = ? ORDER BY rr.review_id, rr.created_at DESC, rr.id DESC", businessId)
                .stream().map(ReviewReportService::camel).toList();
    }

    static Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        row.forEach((k, v) -> out.put("review_ref".equals(k) ? "reviewRef" : k, v));
        return out;
    }
}

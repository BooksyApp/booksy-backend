package com.booksy.platform.admin;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.api.PlatformMessageApi;

/** Back office: the only place a reported review can be hidden or the case rejected. */
@Service
@RequiredArgsConstructor
public class ReviewReportAdminService {

    private final JdbcTemplate jdbc;
    private final PlatformOperationsService ops;
    private final PlatformAdminService admin;
    private final PlatformMessageApi mail;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(String status) {
        String where = status == null || status.isBlank() ? "" : "WHERE rr.status = ? ";
        String sql = "SELECT rr.public_id::text AS ref, rv.public_id::text AS \"reviewRef\", rr.reason, rr.comment, "
                + "rr.status, rr.resolution, rr.admin_note AS \"adminNote\", rr.created_at AS \"createdAt\", "
                + "rr.resolved_at AS \"resolvedAt\", b.name AS \"businessName\", rv.rating, rv.comment AS \"reviewComment\", "
                + "rv.hidden AS \"reviewHidden\" "
                + "FROM review_reports rr JOIN reviews rv ON rv.id = rr.review_id "
                + "LEFT JOIN businesses b ON b.id = rr.business_id " + where
                + "ORDER BY (rr.status = 'CLOSED'), rr.created_at DESC LIMIT 200";
        return where.isEmpty() ? jdbc.queryForList(sql) : jdbc.queryForList(sql, status.toUpperCase(java.util.Locale.ROOT));
    }

    /** action: REVIEW (take it), HIDE (hide the review, close) or REJECT (close, review stays). */
    @Transactional
    public void act(String actor, String ref, String action, String note) {
        java.util.UUID id;
        try {
            id = java.util.UUID.fromString(ref);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Case not found");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, review_id, status FROM review_reports WHERE public_id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Case not found");
        long caseId = ((Number) rows.get(0).get("id")).longValue();
        long reviewId = ((Number) rows.get(0).get("review_id")).longValue();
        if ("CLOSED".equals(rows.get(0).get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The case is already closed");
        }
        String a = action == null ? "" : action.trim().toUpperCase(java.util.Locale.ROOT);
        String n = note == null || note.isBlank() ? null : note.trim();
        switch (a) {
            case "REVIEW" -> jdbc.update("UPDATE review_reports SET status = 'REVIEWING' WHERE id = ?", caseId);
            case "REJECT" -> {
                jdbc.update("UPDATE review_reports SET status = 'CLOSED', resolution = 'REJECTED', admin_note = ?, "
                        + "resolved_at = now() WHERE id = ?", n, caseId);
                admin.audit(actor, "review-report.reject", "review", String.valueOf(reviewId), n);
            }
            case "HIDE" -> {
                if (n == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say why it is being hidden");
                ops.setReviewHidden(actor, reviewId, true, n);
                jdbc.update("UPDATE review_reports SET status = 'CLOSED', resolution = 'HIDDEN', admin_note = ?, "
                        + "resolved_at = now() WHERE id = ?", n, caseId);
                notifyAuthor(reviewId);
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "action must be REVIEW, HIDE or REJECT");
        }
    }

    private void notifyAuthor(long reviewId) {
        try {
            List<String> emails = jdbc.queryForList(
                    "SELECT a.client_email FROM reviews r JOIN appointments a ON a.id = r.appointment_id WHERE r.id = ?",
                    String.class, reviewId);
            if (emails.isEmpty() || emails.get(0) == null || emails.get(0).isBlank()) return;
            mail.broadcastEmail(List.of(emails.get(0)), "Rəyiniz gizlədildi",
                    "Salamlar,\n\nSalon tərəfindən şikayət daxil olduqdan sonra booqi komandası rəyinizi nəzərdən keçirdi "
                    + "və qaydalarımıza uyğun olmadığı üçün onu salonun səhifəsindən gizlətdi.\n\n"
                    + "Suallarınız varsa, bu məktuba cavab yaza bilərsiniz.\n\nbooqi");
        } catch (Exception e) {
            // the decision stands even when the mail does not go
        }
    }
}

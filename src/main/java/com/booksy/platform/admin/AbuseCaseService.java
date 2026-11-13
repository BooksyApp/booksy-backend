package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Turning a suspicion into a decision somebody can review later.
 *
 * The risk page could only ever say "this looks odd". Someone would look, form a private
 * opinion, and close the tab — and the next person to open it saw the same rows with no
 * idea they had already been dismissed. A case carries the finding, who is working it,
 * what was done about it, and the reason it was closed.
 *
 * The enforcement actions live here rather than on the risk page on purpose: every one of
 * them has to be attached to a case, so nothing gets clawed back or banned without a
 * written reason next to it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AbuseCaseService {

    // Setter-injected so hand-built instances in tests need not supply it.
    private com.booksy.platform.security.UserSessionState sessionState;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSessionState(com.booksy.platform.security.UserSessionState sessionState) {
        this.sessionState = sessionState;
    }

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;

    // ----- the queue -----

    public List<Map<String, Object>> cases(String status, String subjectType) {
        StringBuilder sql = new StringBuilder(
                "SELECT c.*, (SELECT COUNT(*) FROM abuse_case_events e WHERE e.case_id = c.id) AS events "
                + "FROM abuse_cases c WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (status != null && !status.isBlank()) {
            if ("open".equalsIgnoreCase(status)) {
                sql.append(" AND c.status IN ('OPEN', 'INVESTIGATING')");
            } else {
                sql.append(" AND c.status = ?");
                args.add(status.toUpperCase());
            }
        }
        if (subjectType != null && !subjectType.isBlank()) {
            sql.append(" AND c.subject_type = ?");
            args.add(subjectType);
        }
        // Open ones first, worst first, because this is a queue and not an archive.
        sql.append(" ORDER BY CASE c.status WHEN 'OPEN' THEN 0 WHEN 'INVESTIGATING' THEN 1 ELSE 2 END, "
                   + "CASE c.severity WHEN 'HIGH' THEN 0 WHEN 'MEDIUM' THEN 1 ELSE 2 END, c.opened_at DESC LIMIT 300");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /** One case with its timeline and whatever the subject actually is. */
    public Map<String, Object> caseDetail(long id) {
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap("SELECT * FROM abuse_cases WHERE id = ?", id);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such case");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("case", row);
        out.put("events", jdbc.queryForList(
                "SELECT actor, action, detail, created_at FROM abuse_case_events "
                + "WHERE case_id = ? ORDER BY created_at", id));
        out.put("subject", subject(String.valueOf(row.get("subject_type")), String.valueOf(row.get("subject_id"))));
        // Everything else ever opened about the same person or salon. A first offence and
        // a fourth one deserve different answers, and this is the only way to tell.
        out.put("history", jdbc.queryForList(
                "SELECT id, signal, summary, status, resolution, opened_at, resolved_at FROM abuse_cases "
                + "WHERE subject_type = ? AND subject_id = ? AND id <> ? ORDER BY opened_at DESC",
                row.get("subject_type"), row.get("subject_id"), id));
        return out;
    }

    /** Whatever the case is about, in enough detail to judge it without leaving the page. */
    private Map<String, Object> subject(String type, String id) {
        try {
            return switch (type) {
                // A user case is opened from several places, and not all of them have an
                // id to hand — the serial-canceller signal groups appointments by email,
                // because the person may not have an account at all.
                case "user" -> jdbc.queryForMap(
                        "SELECT u.id, u.email, u.first_name, u.last_name, u.phone, u.role, u.is_active, "
                        + "u.created_at, u.referral_code, "
                        + "(SELECT COUNT(*) FROM appointments a WHERE LOWER(a.client_email) = LOWER(u.email)) AS bookings, "
                        + "(SELECT COUNT(*) FROM platform_referrals p WHERE p.referrer_user_id = u.id) AS referrals "
                        + "FROM users u WHERE " + (id.contains("@") ? "LOWER(u.email) = LOWER(?)" : "u.id = ?::bigint"),
                        id);
                case "business" -> jdbc.queryForMap(
                        "SELECT id, name, address, country_code, status, suspended_at, created_at, "
                        + "verification_status FROM businesses WHERE id = ?", Long.parseLong(id));
                case "review" -> jdbc.queryForMap(
                        "SELECT r.id, r.rating, r.comment, r.hidden, r.created_at, b.name AS business_name "
                        + "FROM reviews r LEFT JOIN businesses b ON b.id = r.business_id WHERE r.id = ?",
                        Long.parseLong(id));
                case "gift_card" -> jdbc.queryForMap(
                        "SELECT code, initial_amount, balance, status, issued_to_email, created_at "
                        + "FROM gift_cards WHERE code = ?", id);
                case "referral" -> jdbc.queryForMap(
                        "SELECT p.*, r.email AS referrer_email, d.email AS referred_email "
                        + "FROM platform_referrals p JOIN users r ON r.id = p.referrer_user_id "
                        + "JOIN users d ON d.id = p.referred_user_id WHERE p.id = ?", Long.parseLong(id));
                default -> null;
            };
        } catch (Exception e) {
            // A case about something since deleted still has to open.
            return null;
        }
    }

    // ----- opening and working a case -----

    @Transactional
    public Map<String, Object> open(String actor, String subjectType, String subjectId, String signal,
                                    String summary, String severity) {
        if (subjectType == null || subjectId == null || summary == null || summary.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A case needs a subject and a summary");
        }
        String level = severity == null || severity.isBlank() ? "MEDIUM" : severity.toUpperCase();
        if (!List.of("LOW", "MEDIUM", "HIGH").contains(level)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Severity is low, medium or high");
        }

        // The same signal about the same subject is the same case. Opening a second one
        // splits the history and makes a repeat offender look like two first offences.
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT * FROM abuse_cases WHERE subject_type = ? AND subject_id = ? AND signal = ? "
                + "AND status IN ('OPEN', 'INVESTIGATING')",
                subjectType, subjectId, signal == null ? "manual" : signal);
        if (!existing.isEmpty()) return existing.get(0);

        Long id = jdbc.queryForObject(
                "INSERT INTO abuse_cases (subject_type, subject_id, signal, summary, severity, opened_by) "
                + "VALUES (?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class, subjectType, subjectId, signal == null ? "manual" : signal, summary, level, actor);
        event(actor, id, "opened", summary);
        admin.audit(actor, "case.open", subjectType, subjectId, summary);
        return jdbc.queryForMap("SELECT * FROM abuse_cases WHERE id = ?", id);
    }

    @Transactional
    public void assign(String actor, long caseId, String assignee) {
        jdbc.update("UPDATE abuse_cases SET assigned_to = ?, status = CASE WHEN status = 'OPEN' "
                    + "THEN 'INVESTIGATING' ELSE status END WHERE id = ?", assignee, caseId);
        event(actor, caseId, "assigned", assignee);
    }

    @Transactional
    public void comment(String actor, long caseId, String text) {
        if (text == null || text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An empty note helps nobody");
        }
        event(actor, caseId, "note", text.trim());
    }

    /**
     * Closing it, either way.
     *
     * A dismissal needs a reason as much as a confirmation does: "looked at it, they are a
     * couple sharing a phone" is exactly what the next person needs to read.
     */
    @Transactional
    public void resolve(String actor, long caseId, boolean confirmed, String resolution) {
        if (resolution == null || resolution.trim().length() < 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say what you decided and why");
        }
        int rows = jdbc.update(
                "UPDATE abuse_cases SET status = ?, resolution = ?, resolved_by = ?, resolved_at = now() WHERE id = ?",
                confirmed ? "CONFIRMED" : "DISMISSED", resolution.trim(), actor, caseId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such case");
        event(actor, caseId, confirmed ? "confirmed" : "dismissed", resolution.trim());
        admin.audit(actor, confirmed ? "case.confirm" : "case.dismiss", "case", String.valueOf(caseId), resolution);
    }

    private void event(String actor, long caseId, String action, String detail) {
        try {
            jdbc.update("INSERT INTO abuse_case_events (case_id, actor, action, detail) VALUES (?, ?, ?, ?)",
                    caseId, actor, action, detail);
        } catch (Exception e) {
            log.warn("Could not write case event {} on {}: {}", action, caseId, e.toString());
        }
    }

    // ----- enforcement -----

    /**
     * Taking back a referral reward that was paid for a signup that was not real.
     *
     * The points went into a per-salon loyalty balance, so the clawback has to come out of
     * the same place rather than a platform-level counter that does not exist. The balance
     * cannot go negative — a partly-spent reward comes back as far as it can and the
     * shortfall is recorded rather than forced.
     */
    @Transactional
    public Map<String, Object> clawBackReferral(String actor, long caseId, long referralId) {
        Map<String, Object> referral;
        try {
            referral = jdbc.queryForMap("SELECT * FROM platform_referrals WHERE id = ?", referralId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such referral");
        }
        long points = referral.get("reward_points") == null ? 0 : ((Number) referral.get("reward_points")).longValue();
        Long businessId = referral.get("business_id") == null ? null
                : ((Number) referral.get("business_id")).longValue();
        long recovered = 0;

        if (points > 0 && businessId != null) {
            String referrerEmail = jdbc.queryForObject(
                    "SELECT email FROM users WHERE id = ?", String.class,
                    ((Number) referral.get("referrer_user_id")).longValue());
            List<Map<String, Object>> accounts = jdbc.queryForList(
                    "SELECT a.id, a.points_balance FROM loyalty_accounts a "
                    + "JOIN clients c ON c.id = a.client_id "
                    + "WHERE a.business_id = ? AND LOWER(c.email) = LOWER(?)", businessId, referrerEmail);
            if (!accounts.isEmpty()) {
                long accountId = ((Number) accounts.get(0).get("id")).longValue();
                long balance = ((Number) accounts.get(0).get("points_balance")).longValue();
                recovered = Math.min(points, balance);
                if (recovered > 0) {
                    jdbc.update("UPDATE loyalty_accounts SET points_balance = points_balance - ?, updated_at = now() "
                                + "WHERE id = ?", recovered, accountId);
                    jdbc.update("INSERT INTO loyalty_ledger (account_id, delta, reason) VALUES (?, ?, 'CLAWBACK')",
                            accountId, -recovered);
                }
            }
        }

        jdbc.update("UPDATE platform_referrals SET status = 'CANCELLED' WHERE id = ?", referralId);

        String detail = "referral " + referralId + ": " + recovered + " of " + points + " points recovered";
        event(actor, caseId, "referral_clawback", detail);
        admin.audit(actor, "referral.clawback", "referral", String.valueOf(referralId), detail);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("awarded", points);
        out.put("recovered", recovered);
        out.put("shortfall", points - recovered);
        return out;
    }

    /** Blocking the account, from inside the case, so the ban and its reason stay together. */
    @Transactional
    public void blockAccount(String actor, long caseId, long userId, String reason) {
        int rows = jdbc.update("UPDATE users SET is_active = false, updated_at = now() WHERE id = ?", userId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        try {
            jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
            if (sessionState != null) sessionState.revokeAll(userId);
        } catch (Exception e) {
            log.warn("Could not end sessions for blocked user {}: {}", userId, e.toString());
        }
        event(actor, caseId, "account_blocked", reason);
        admin.audit(actor, "user.block", "user", String.valueOf(userId), reason);
    }
}

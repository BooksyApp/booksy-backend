package com.booksy.platform.ops;

import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Alerts engine: every minute, look for REAL customer trouble and tell the founder (e-mail + Telegram).
 * Real traffic only: login failures must come from origin OTHER (never GOOGLE / APPLE / TEST), and rows
 * belonging to is_test users or businesses are ignored. One alert per dedupe key per 6 hours. A failure in
 * one trigger never stops the others, and nothing is ever thrown out of the job.
 */
@Service
@Slf4j
public class AlertService {

    public static final List<String> KINDS = List.of("FAILED_LOGIN", "BOOKING_ERROR", "SERVER_ERROR", "DELIVERY_FAILED",
            "SUPPORT_LATE", "APPLICATION_LATE", "ASSISTED_LATE", "SIGNUP_STUCK");
    static final int RETENTION_DAYS = 30;
    private static final int PER_TRIGGER = 5;

    private static final String NOT_TEST_USER_EMAIL =
            " AND NOT EXISTS (SELECT 1 FROM users tu WHERE tu.is_test AND lower(tu.email) = ";

    record Candidate(String kind, String severity, String dedupeKey, String title, String detail, String link) {}

    private final JdbcTemplate jdbc;
    private final AlertChannels channels;

    public AlertService(JdbcTemplate jdbc, AlertChannels channels) {
        this.jdbc = jdbc;
        this.channels = channels;
    }

    @Scheduled(fixedDelayString = "${ops.alerts.interval-ms:60000}", initialDelayString = "${ops.alerts.initial-delay-ms:90000}")
    @SchedulerLock(name = "opsAlerts", lockAtMostFor = "PT5M", lockAtLeastFor = "PT30S")
    public void run() {
        try {
            for (String kind : KINDS) {
                try {
                    if (!channels.kindEnabled(kind)) continue;
                    for (Candidate c : candidates(kind)) {
                        try {
                            raise(c);
                        } catch (RuntimeException e) {
                            log.warn("Alert {} could not be raised: {}", kind, e.getClass().getSimpleName());
                        }
                    }
                } catch (RuntimeException e) {
                    log.warn("Alert trigger {} failed: {}", kind, e.toString());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Alerts job failed: {}", e.toString());
        }
    }

    @Scheduled(cron = "${ops.alerts.purge-cron:0 50 3 * * *}")
    @SchedulerLock(name = "opsAlertsPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void purgeOld() {
        try {
            int n = jdbc.update("DELETE FROM ops_alerts WHERE created_at < now() - make_interval(days => ?)", RETENTION_DAYS);
            if (n > 0) log.info("Purged {} ops alert row(s) older than {} days", n, RETENTION_DAYS);
        } catch (RuntimeException e) {
            log.warn("ops_alerts purge failed: {}", e.toString());
        }
    }

    // ---- raise + dedupe ---------------------------------------------------------------------------------------

    boolean raise(Candidate c) {
        Integer seen = jdbc.queryForObject("SELECT COUNT(*) FROM ops_alerts WHERE dedupe_key = ? "
                + "AND created_at > now() - interval '6 hours'", Integer.class, c.dedupeKey());
        if (seen != null && seen > 0) return false;
        Map<String, String> r = channels.send(c.title(), c.detail(), c.link());
        String email = r.get("email");
        String tg = r.get("telegram");
        String status = AlertChannels.SENT.equals(email) || AlertChannels.SENT.equals(tg) ? "SENT"
                : AlertChannels.FAILED.equals(email) || AlertChannels.FAILED.equals(tg) ? "FAILED" : "SKIPPED";
        jdbc.update("INSERT INTO ops_alerts (severity, kind, dedupe_key, title, detail, link_path, status, channel_result) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                c.severity(), c.kind(), clip(c.dedupeKey(), 200), clip(c.title(), 200), clip(c.detail(), 500), c.link(),
                status, "email=" + email + ",telegram=" + tg);
        return true;
    }

    // ---- triggers ---------------------------------------------------------------------------------------------

    List<Candidate> candidates(String kind) {
        return switch (kind) {
            case "FAILED_LOGIN" -> failedLogin();
            case "BOOKING_ERROR" -> serverErrors(true);
            case "SERVER_ERROR" -> serverErrors(false);
            case "DELIVERY_FAILED" -> deliveryFailed();
            case "SUPPORT_LATE" -> supportLate();
            case "APPLICATION_LATE" -> applicationLate();
            case "ASSISTED_LATE" -> assistedLate();
            case "SIGNUP_STUCK" -> signupStuck();
            default -> List.of();
        };
    }

    private List<Candidate> failedLogin() {
        List<Candidate> out = new ArrayList<>();
        // 1) the same e-mail failing 3+ times in 10 minutes
        jdbc.query("SELECT la.email, COUNT(*) AS n FROM login_attempts la WHERE la.origin = 'OTHER' AND la.email IS NOT NULL "
                + "AND la.created_at > now() - interval '10 minutes' AND "
                + OpsHints.OPEN_ATTEMPT + NOT_TEST_USER_EMAIL + "la.email) GROUP BY la.email HAVING COUNT(*) >= 3 ORDER BY COUNT(*) DESC LIMIT " + PER_TRIGGER,
                rs -> {
                    String email = rs.getString("email");
                    out.add(new Candidate("FAILED_LOGIN", "medium", "FAILED_LOGIN:" + email, "Giriş alınmır",
                            email + " 10 dəqiqədə " + rs.getInt("n") + " dəfə giriş edə bilmədi", loginLink(email)));
                });
        // 2) any failure of an e-mail that HAS an account and is locked right now
        jdbc.query("SELECT la.email, u.id, COUNT(*) AS n FROM login_attempts la JOIN users u ON lower(u.email) = la.email "
                + "WHERE la.origin = 'OTHER' AND la.created_at > now() - interval '10 minutes' AND u.is_test = false AND " + OpsHints.OPEN_ATTEMPT + " "
                + "AND u.deleted_at IS NULL AND u.locked_until > now() GROUP BY la.email, u.id LIMIT " + PER_TRIGGER, rs -> {
                    String email = rs.getString("email");
                    out.add(new Candidate("FAILED_LOGIN", "high", "FAILED_LOGIN_LOCKED:" + email, "Hesab bloklanıb, giriş alınmır",
                            email + " bloklanıb və hələ də daxil olmağa çalışır", "/people/" + rs.getLong("id")));
                });
        return out;
    }

    private static String loginLink(String email) {
        return "/login-attempts";
    }

    /** audit_log rows with status >= 500 in the last 5 minutes, grouped by route; booking paths are their own kind. */
    private List<Candidate> serverErrors(boolean booking) {
        String bookingPath = "(a.path ILIKE '%appointment%' OR a.path ILIKE '%booking%')";
        List<Candidate> out = new ArrayList<>();
        jdbc.query("SELECT a.method, regexp_replace(regexp_replace(a.path, '/[0-9]+', '/{id}', 'g'), "
                + "'/[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}', '/{id}', 'g') AS route, COUNT(*) AS n, MAX(a.status) AS st "
                + "FROM audit_log a WHERE a.status >= 500 AND a.created_at > now() - interval '5 minutes' "
                + "AND " + (booking ? "" : "NOT ") + bookingPath
                + " AND NOT EXISTS (SELECT 1 FROM users tu WHERE tu.id = a.actor_user_id AND tu.is_test) "
                + "AND NOT EXISTS (SELECT 1 FROM businesses tb WHERE tb.id = a.business_id AND tb.is_test) "
                + "GROUP BY a.method, route ORDER BY COUNT(*) DESC LIMIT " + PER_TRIGGER, rs -> {
                    String route = rs.getString("method") + " " + rs.getString("route");
                    int n = rs.getInt("n");
                    out.add(new Candidate(booking ? "BOOKING_ERROR" : "SERVER_ERROR", booking ? "high" : "medium",
                            (booking ? "BOOKING_ERROR:" : "SERVER_ERROR:") + route,
                            booking ? "Rezerv xətası" : "Server xətası",
                            route + " 5 dəqiqədə " + n + " dəfə " + rs.getInt("st") + " verdi", "/access"));
                });
        return out;
    }

    /** Failed notification / e-mail deliveries (notification_log.status = FAILED), not our own alert mails. */
    private List<Candidate> deliveryFailed() {
        List<Candidate> out = new ArrayList<>();
        jdbc.query("SELECT n.type, COUNT(*) AS c FROM notification_log n WHERE n.status = 'FAILED' AND n.type <> 'OPS_ALERT' "
                + "AND n.created_at > now() - interval '5 minutes' "
                + "AND NOT EXISTS (SELECT 1 FROM users tu WHERE tu.is_test AND lower(tu.email) = lower(n.recipient_email)) "
                + "GROUP BY n.type ORDER BY COUNT(*) DESC LIMIT " + PER_TRIGGER, rs -> {
                    out.add(new Candidate("DELIVERY_FAILED", "medium", "DELIVERY_FAILED:" + rs.getString("type"),
                            "Bildiriş çatmadı", rs.getString("type") + ": 5 dəqiqədə " + rs.getInt("c") + " göndəriş alınmadı",
                            "/health"));
                });
        return out;
    }

    private List<Candidate> supportLate() {
        List<Candidate> out = new ArrayList<>();
        jdbc.query("SELECT t.id, t.ref, t.subject FROM support_tickets t WHERE t.status IN ('NEW','OPEN') "
                + "AND t.last_author_type = 'USER' AND t.last_message_at < now() - interval '60 minutes' "
                + "AND t.created_at > now() - interval '14 days' "
                + "AND NOT EXISTS (SELECT 1 FROM users tu WHERE tu.is_test AND (tu.id = t.user_id OR lower(tu.email) = lower(t.email))) "
                + "AND NOT EXISTS (SELECT 1 FROM businesses tb WHERE tb.is_test AND tb.id = t.business_id) "
                + "ORDER BY t.last_message_at LIMIT " + PER_TRIGGER, rs -> {
                    out.add(new Candidate("SUPPORT_LATE", "medium", "SUPPORT_LATE:" + rs.getLong("id"),
                            "Sorğuya cavab verilməyib", "#" + rs.getString("ref") + " " + rs.getString("subject")
                                    + " — 60 dəqiqədən çoxdur gözləyir", "/support"));
                });
        return out;
    }

    private List<Candidate> applicationLate() {
        List<Candidate> out = new ArrayList<>();
        jdbc.query("SELECT b.id, b.name FROM businesses b WHERE b.approval_status = 'PENDING' AND b.is_test = false "
                + "AND b.created_at < now() - interval '24 hours' ORDER BY b.created_at LIMIT " + PER_TRIGGER, rs -> {
                    out.add(new Candidate("APPLICATION_LATE", "medium", "APPLICATION_LATE:" + rs.getLong("id"),
                            "Salon müraciəti gözləyir", rs.getString("name") + " — 24 saatdan çoxdur təsdiq gözləyir",
                            "/businesses"));
                });
        return out;
    }

    /** No open tracking exists: "unopened" = invite sent more than 24h ago and the claim link was never used. */
    private List<Candidate> assistedLate() {
        List<Candidate> out = new ArrayList<>();
        jdbc.query("SELECT a.id, a.owner_email FROM assisted_salons a JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.invite_sent_at IS NOT NULL AND a.invite_sent_at < now() - interval '24 hours' "
                + "AND a.claimed_at IS NULL AND a.revoked_at IS NULL AND b.is_test = false "
                + "AND a.invite_sent_at > now() - interval '14 days' "
                + "AND NOT EXISTS (SELECT 1 FROM users tu WHERE tu.is_test AND tu.id = a.owner_user_id) "
                + "ORDER BY a.invite_sent_at LIMIT " + PER_TRIGGER, rs -> {
                    out.add(new Candidate("ASSISTED_LATE", "medium", "ASSISTED_LATE:" + rs.getLong("id"),
                            "Dəvət e-poçtu açılmayıb", rs.getString("owner_email") + " — 24 saatdan çoxdur salonu qəbul etməyib",
                            "/assisted"));
                });
        return out;
    }

    private List<Candidate> signupStuck() {
        List<Candidate> out = new ArrayList<>();
        jdbc.query("SELECT u.id, u.email FROM users u WHERE u.role = 'BUSINESS_OWNER' AND COALESCE(u.email_verified, false) = false "
                + "AND COALESCE(u.is_active, true) AND u.is_test = false AND u.deleted_at IS NULL AND u.oauth_provider IS NULL "
                + "AND u.created_at < now() - interval '30 minutes' AND u.created_at > now() - interval '24 hours' "
                + "ORDER BY u.created_at LIMIT " + PER_TRIGGER, rs -> {
                    out.add(new Candidate("SIGNUP_STUCK", "medium", "SIGNUP_STUCK:" + rs.getLong("id"),
                            "Qeydiyyat yarımçıq qalıb", rs.getString("email") + " qeydiyyatdan keçib, amma e-poçtu 30 dəqiqədən çoxdur təsdiqlənməyib",
                            "/people/" + rs.getLong("id")));
                });
        return out;
    }

    // ---- read side --------------------------------------------------------------------------------------------

    public List<Map<String, Object>> recent(int limit) {
        int n = Math.min(Math.max(limit, 1), 200);
        return jdbc.query("SELECT id, created_at, severity, kind, title, detail, link_path, status FROM ops_alerts "
                + "ORDER BY created_at DESC, id DESC LIMIT ?", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("at", rs.getTimestamp("created_at").toLocalDateTime().toInstant(ZoneOffset.UTC).toString());
            m.put("severity", rs.getString("severity"));
            m.put("kind", rs.getString("kind"));
            m.put("title", rs.getString("title"));
            m.put("detail", rs.getString("detail"));
            m.put("linkPath", rs.getString("link_path"));
            m.put("status", rs.getString("status"));
            return m;
        }, n);
    }

    private static String clip(String s, int max) {
        return s == null ? null : s.length() <= max ? s : s.substring(0, max);
    }
}

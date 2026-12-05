package com.booksy.platform.ops;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.api.AccountRecoveryApi;
import com.booksy.auth.service.EmailOtpService;

/**
 * "Who is this person and what went wrong": one card per account for the back office (FULL admins only).
 * Everything here is read-only except {@link #act}, which reuses the existing unlock / password-reset /
 * signup-verification paths and writes admin_audit for every action. It never returns or logs a password or token.
 */
@Service
@Slf4j
public class PeopleService {

    private static final String USER_COLS = "u.id, u.first_name, u.last_name, u.email, u.phone, u.role, "
            + "COALESCE(u.email_verified, false) AS email_verified, COALESCE(u.is_active, true) AS is_active, "
            + "u.locked_until, u.created_at, u.failed_login_count, "
            + "COALESCE(u.business_id, (SELECT MIN(ob.id) FROM businesses ob WHERE ob.owner_id = u.id)) AS biz_id";
    private static final String USER_FROM = " FROM users u LEFT JOIN businesses b ON b.id = "
            + "COALESCE(u.business_id, (SELECT MIN(ob.id) FROM businesses ob WHERE ob.owner_id = u.id)) ";

    private final JdbcTemplate jdbc;
    private final AccountRecoveryApi recovery;
    private final ObjectProvider<EmailOtpService> otp;

    public PeopleService(JdbcTemplate jdbc, AccountRecoveryApi recovery, ObjectProvider<EmailOtpService> otp) {
        this.jdbc = jdbc;
        this.recovery = recovery;
        this.otp = otp;
    }

    // ---- lookup -----------------------------------------------------------------------------------------------

    public List<Map<String, Object>> lookup(String q) {
        String t = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        if (t.length() < 2) return List.of();
        String like = "%" + escapeLike(t) + "%";
        String phoneLike = "%" + escapeLike(t.replace(" ", "")) + "%";
        return jdbc.query("SELECT " + USER_COLS + ", b.name AS biz_name" + USER_FROM
                        + "WHERE u.deleted_at IS NULL AND (lower(u.email) LIKE ? OR replace(COALESCE(u.phone, ''), ' ', '') LIKE ? "
                        + "OR lower(COALESCE(u.first_name, '') || ' ' || COALESCE(u.last_name, '')) LIKE ? "
                        + "OR lower(COALESCE(b.name, '')) LIKE ?) "
                        + "ORDER BY (lower(u.email) = ?) DESC, u.id DESC LIMIT 10",
                (rs, i) -> userMap(rs, false), like, phoneLike, like, like, t);
    }

    private Map<String, Object> userMap(java.sql.ResultSet rs, boolean withFailed) throws java.sql.SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", "USER");
        m.put("id", rs.getLong("id"));
        String name = ((nz(rs.getString("first_name")) + " " + nz(rs.getString("last_name"))).trim());
        m.put("name", name.isEmpty() ? null : name);
        m.put("email", rs.getString("email"));
        m.put("phone", rs.getString("phone"));
        m.put("role", rs.getString("role"));
        m.put("emailVerified", rs.getBoolean("email_verified"));
        m.put("isActive", rs.getBoolean("is_active"));
        Timestamp lu = rs.getTimestamp("locked_until");
        m.put("lockedUntil", lu != null && OpsHints.isFuture(lu.toLocalDateTime()) ? iso(lu.toLocalDateTime()) : null);
        m.put("createdAt", iso(rs.getTimestamp("created_at")));
        long biz = rs.getLong("biz_id");
        boolean hasBiz = !rs.wasNull();
        m.put("businessId", hasBiz ? biz : null);
        m.put("businessName", hasBiz ? rs.getString("biz_name") : null);
        if (withFailed) m.put("failedLoginCount", rs.getInt("failed_login_count"));
        return m;
    }

    // ---- card -------------------------------------------------------------------------------------------------

    public Map<String, Object> card(long userId) {
        return cardWhere("u.id = ?", userId);
    }

    public Map<String, Object> cardByEmail(String email) {
        String e = OpsHints.lower(email);
        if (e == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No account");
        return cardWhere("lower(u.email) = ?", e);
    }

    private Map<String, Object> cardWhere(String cond, Object arg) {
        List<Map<String, Object>> rows = jdbc.query("SELECT " + USER_COLS + ", b.name AS biz_name" + USER_FROM
                + "WHERE u.deleted_at IS NULL AND " + cond + " LIMIT 1", (rs, i) -> userMap(rs, true), arg);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No account");
        Map<String, Object> user = rows.get(0);
        long id = (Long) user.get("id");
        String email = OpsHints.lower((String) user.get("email"));

        int wrongPw24h = email == null ? 0 : count("SELECT COUNT(*) FROM login_attempts la WHERE la.email = ? "
                + "AND la.reason = 'WRONG_PASSWORD' AND la.created_at > now() - interval '24 hours' AND " + OpsHints.OPEN_ATTEMPT, email);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user", user);
        out.put("flags", flags(user));
        out.put("hint", hint(user, wrongPw24h));
        out.put("timeline", timeline(id, email));
        out.put("bookings", bookings(email));
        out.put("tickets", tickets(id, email));
        out.put("notes", notes(id));
        return out;
    }

    List<Map<String, Object>> flags(Map<String, Object> u) {
        List<Map<String, Object>> f = new ArrayList<>();
        f.add(flag("account", "ok", "Hesab var"));
        if (Boolean.TRUE.equals(u.get("emailVerified"))) f.add(flag("email", "ok", "E-poçt təsdiqlənib"));
        else f.add(flag("email_unverified", "warn", "E-poçt təsdiqlənməyib"));
        if (u.get("lockedUntil") != null) {
            f.add(flag("locked", "bad", "Bloklanıb (" + minutesLeft((String) u.get("lockedUntil")) + " dəq qalıb)"));
        }
        if (!Boolean.TRUE.equals(u.get("isActive"))) f.add(flag("inactive", "bad", "Deaktivdir"));
        int failed = ((Number) u.get("failedLoginCount")).intValue();
        if (failed > 0) f.add(flag("failed_logins", "warn", "Ardıcıl uğursuz giriş: " + failed));
        return f;
    }

    private static long minutesLeft(String isoLocked) {
        long s = Duration.between(java.time.Instant.now(), java.time.Instant.parse(isoLocked)).getSeconds();
        return Math.max(1, (s + 59) / 60);
    }

    Map<String, Object> hint(Map<String, Object> u, int wrongPw24h) {
        if (u.get("lockedUntil") != null) {
            return OpsHints.hint("Çox səhv cəhd səbəbindən hesab müvəqqəti bloklanıb",
                    "Bloku aç və şifrə yeniləmə linki göndər", "UNLOCK_AND_RESET");
        }
        if (!Boolean.TRUE.equals(u.get("isActive"))) {
            return OpsHints.hint("Hesab deaktivdir", "Deaktivasiyanın səbəbini yoxla", "NONE");
        }
        if (!Boolean.TRUE.equals(u.get("emailVerified"))) {
            return OpsHints.hint("E-poçt təsdiqlənməyib, ona görə giriş tam açılmır",
                    "Təsdiq kodunu yenidən göndər", "RESEND_VERIFICATION");
        }
        if (wrongPw24h > 0) {
            return OpsHints.hint("Son 24 saatda şifrəni səhv yazıb (" + wrongPw24h + " dəfə)",
                    "Şifrə yeniləmə linki göndər", "SEND_PASSWORD_RESET");
        }
        return OpsHints.hint("Hesabda problem görünmür", "Əlavə addım lazım deyil", "NONE");
    }

    private static Map<String, Object> flag(String key, String tone, String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("tone", tone);
        m.put("text", text);
        return m;
    }

    private record Ev(java.time.Instant at, Map<String, Object> m) {}

    private static void ev(List<Ev> out, LocalDateTime at, String kind, String text, String tone) {
        if (at == null) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("at", iso(at));
        m.put("kind", kind);
        m.put("text", text);
        m.put("tone", tone);
        out.add(new Ev(at.toInstant(ZoneOffset.UTC), m));
    }

    List<Map<String, Object>> timeline(long userId, String email) {
        List<Ev> evs = new ArrayList<>();
        try {
            if (email != null) {
                jdbc.query("SELECT created_at, reason, app FROM login_attempts WHERE email = ? "
                        + "AND created_at > now() - interval '7 days' ORDER BY created_at DESC LIMIT 40", rs -> {
                    ev(evs, rs.getTimestamp("created_at").toLocalDateTime(), "LOGIN_FAILED",
                            "Giriş alınmadı: " + reasonText(rs.getString("reason")), "bad");
                }, email);
                jdbc.query("SELECT a.created_at, a.status, a.service_name, b.name AS biz FROM appointments a "
                        + "LEFT JOIN businesses b ON b.id = a.business_id WHERE lower(a.client_email) = ? "
                        + "AND a.created_at > now() - interval '7 days' ORDER BY a.created_at DESC LIMIT 20", rs -> {
                    String st = rs.getString("status");
                    ev(evs, rs.getTimestamp("created_at").toLocalDateTime(), "BOOKING",
                            "Rezerv: " + nz(rs.getString("biz")) + (rs.getString("service_name") == null ? "" : " / " + rs.getString("service_name"))
                                    + " (" + st + ")", bookingTone(st));
                }, email);
                jdbc.query("SELECT created_at, type, error_message FROM notification_log WHERE lower(recipient_email) = ? "
                        + "AND status = 'FAILED' AND created_at > now() - interval '7 days' ORDER BY created_at DESC LIMIT 20", rs -> {
                    ev(evs, rs.getTimestamp("created_at").toLocalDateTime(), "NOTIFICATION",
                            "Bildiriş çatmadı: " + rs.getString("type"), "bad");
                }, email);
            }
            jdbc.query("SELECT created_at, subject, status FROM support_tickets WHERE (user_id = ? OR lower(email) = ?) "
                    + "AND created_at > now() - interval '7 days' ORDER BY created_at DESC LIMIT 20", rs -> {
                ev(evs, rs.getTimestamp("created_at").toLocalDateTime(), "TICKET",
                        "Sorğu: " + rs.getString("subject") + " (" + rs.getString("status") + ")", "info");
            }, userId, email == null ? "" : email);
            jdbc.query("SELECT created_at, actor_email, action FROM admin_audit WHERE target_type = 'user' AND target_id = ? "
                    + "AND created_at > now() - interval '7 days' ORDER BY created_at DESC LIMIT 20", rs -> {
                ev(evs, rs.getTimestamp("created_at").toLocalDateTime(), "ADMIN",
                        "Admin: " + rs.getString("action") + " (" + rs.getString("actor_email") + ")", "info");
            }, String.valueOf(userId));
        } catch (RuntimeException e) {
            log.warn("People timeline partial for user {}: {}", userId, e.toString());
        }
        evs.sort(Comparator.comparing(Ev::at).reversed());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Ev e : evs) {
            if (out.size() >= 40) break;
            out.add(e.m());
        }
        return out;
    }

    private static String bookingTone(String st) {
        if (st == null) return "info";
        return switch (st) {
            case "CANCELLED", "NO_SHOW" -> "warn";
            case "COMPLETED", "CONFIRMED" -> "ok";
            default -> "info";
        };
    }

    private static String reasonText(String r) {
        if (r == null) return "naməlum";
        return switch (r) {
            case "WRONG_PASSWORD" -> "şifrə səhvdir";
            case "NO_ACCOUNT" -> "hesab yoxdur";
            case "LOCKED" -> "hesab bloklu";
            case "EMAIL_NOT_VERIFIED" -> "e-poçt təsdiqlənməyib";
            case "INACTIVE" -> "hesab deaktivdir";
            default -> r;
        };
    }

    List<Map<String, Object>> bookings(String email) {
        if (email == null) return List.of();
        return jdbc.query("SELECT a.id, a.appointment_date, a.start_time, a.status, a.service_name, b.name AS biz "
                + "FROM appointments a LEFT JOIN businesses b ON b.id = a.business_id WHERE lower(a.client_email) = ? "
                + "ORDER BY a.created_at DESC LIMIT 5", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("at", rs.getDate("appointment_date").toLocalDate() + "T" + rs.getTime("start_time").toLocalTime());
            m.put("status", rs.getString("status"));
            m.put("businessName", rs.getString("biz"));
            m.put("serviceName", rs.getString("service_name"));
            return m;
        }, email);
    }

    List<Map<String, Object>> tickets(long userId, String email) {
        return jdbc.query("SELECT id, created_at, subject, status FROM support_tickets WHERE user_id = ? OR lower(email) = ? "
                + "ORDER BY created_at DESC LIMIT 5", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("at", iso(rs.getTimestamp("created_at")));
            m.put("subject", rs.getString("subject"));
            m.put("status", rs.getString("status"));
            return m;
        }, userId, email == null ? "" : email);
    }

    List<Map<String, Object>> notes(long userId) {
        return jdbc.query("SELECT id, created_at, author_email, note FROM people_notes WHERE user_id = ? "
                + "ORDER BY created_at DESC, id DESC LIMIT 30", (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("at", iso(rs.getTimestamp("created_at")));
            m.put("by", rs.getString("author_email"));
            m.put("text", rs.getString("note"));
            return m;
        }, userId);
    }

    // ---- actions ----------------------------------------------------------------------------------------------

    @Transactional
    public Map<String, Object> act(String actor, long userId, String action, String note) {
        String a = action == null ? "" : action.trim().toUpperCase(Locale.ROOT);
        if (!OpsHints.ACTIONS.contains(a)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown action");
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT email, COALESCE(is_active, true) AS is_active FROM users WHERE id = ? AND deleted_at IS NULL", userId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        String email = (String) rows.get(0).get("email");
        switch (a) {
            case "UNLOCK" -> {
                jdbc.update("UPDATE users SET failed_login_count = 0, locked_until = NULL WHERE id = ?", userId);
                audit(actor, "people.unlock", userId, null);
                return result(true, "Blok açıldı");
            }
            case "SEND_PASSWORD_RESET" -> {
                if (!Boolean.TRUE.equals(rows.get(0).get("is_active"))) return result(false, "Hesab deaktivdir");
                recovery.sendPasswordSetup(email);
                audit(actor, "people.password_reset_sent", userId, null);
                return result(true, "Şifrə yeniləmə linki göndərildi (son 1 dəqiqədə göndərilibsə təkrar getməyə bilər)");
            }
            case "RESEND_VERIFICATION" -> {
                EmailOtpService svc = otp.getIfAvailable();
                if (svc == null) return result(false, "E-poçt təsdiqi bu mühitdə söndürülüb");
                EmailOtpService.Issue issue = svc.issue(email, userId, EmailOtpService.Purpose.SIGNUP_VERIFY, null);
                audit(actor, "people.verification_resent", userId, issue.sent() ? null : "throttled");
                return issue.sent() ? result(true, "Təsdiq kodu göndərildi")
                        : result(false, "Bir az gözləyin: " + issue.retryAfterSeconds() + " san sonra yenidən cəhd edin");
            }
            case "MARK_EMAIL_VERIFIED" -> {
                jdbc.update("UPDATE users SET email_verified = true WHERE id = ?", userId);
                audit(actor, "people.email_verified", userId, null);
                return result(true, "E-poçt təsdiqlənmiş kimi işarələndi");
            }
            default -> {
                String text = note == null ? "" : note.trim();
                if (text.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Note is empty");
                if (text.length() > 2000) text = text.substring(0, 2000);
                jdbc.update("INSERT INTO people_notes (user_id, author_email, note) VALUES (?, ?, ?)", userId, actor, text);
                audit(actor, "people.note_added", userId, text.length() > 200 ? text.substring(0, 197) + "..." : text);
                return result(true, "Qeyd əlavə olundu");
            }
        }
    }

    private void audit(String actor, String action, long userId, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?, ?, 'user', ?, ?)",
                    actor == null ? "unknown" : actor, action, String.valueOf(userId), detail);
        } catch (RuntimeException e) {
            log.warn("Could not write audit row for {} {}: {}", action, userId, e.toString());
        }
    }

    private static Map<String, Object> result(boolean ok, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put("message", message);
        return m;
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    static String iso(Timestamp t) {
        return t == null ? null : iso(t.toLocalDateTime());
    }

    static String iso(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC).toString();
    }
}

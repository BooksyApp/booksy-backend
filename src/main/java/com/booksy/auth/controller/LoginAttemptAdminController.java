package com.booksy.auth.controller;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Failed sign-ins for the back office (FULL admins only, see AdminAccess). Full e-mail, never an IP. */
@RestController
@RequestMapping("/api/admin/login-attempts")
@PreAuthorize("hasRole('ADMIN')")
public class LoginAttemptAdminController {

    private static final Logger log = LoggerFactory.getLogger(LoginAttemptAdminController.class);
    private static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    private static final Set<String> REASONS =
            Set.of("NO_ACCOUNT", "WRONG_PASSWORD", "LOCKED", "INACTIVE", "EMAIL_NOT_VERIFIED");
    private static final Set<String> ORIGINS = Set.of("GOOGLE", "APPLE", "OTHER", "TEST");
    private static final int PAGE_SIZE = 50;

    private final JdbcTemplate jdbc;
    private final com.booksy.platform.ops.OpsHints hints;

    public LoginAttemptAdminController(JdbcTemplate jdbc, com.booksy.platform.ops.OpsHints hints) {
        this.jdbc = jdbc;
        this.hints = hints;
    }

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String reason,
            @RequestParam(required = false) String app,
            @RequestParam(required = false) String origin,
            @RequestParam(required = false) String handled,
            @RequestParam(defaultValue = "0") int page) {
        LocalDate today = LocalDate.now(BAKU);
        LocalDate t = to == null ? today : to;
        LocalDate f = from == null ? t.minusDays(6) : from;
        if (f.isAfter(t)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from is after to");
        String r = blank(reason) == null ? null : reason.trim().toUpperCase();
        String o = blank(origin) == null ? null : origin.trim().toUpperCase();
        String a = blank(app) == null ? null : app.trim().toLowerCase();
        if (r != null && !REASONS.contains(r)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown reason");
        if (o != null && !ORIGINS.contains(o)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "unknown origin");

        boolean openOnly = "open".equalsIgnoreCase(blank(handled) == null ? "all" : handled.trim());
        StringBuilder where = new StringBuilder("la.created_at >= ? AND la.created_at < ?");
        if (openOnly) where.append(" AND ").append(com.booksy.platform.ops.OpsHints.OPEN_ATTEMPT);
        List<Object> args = new ArrayList<>(List.of(utc(f), utc(t.plusDays(1))));
        if (r != null) {
            where.append(" AND la.reason = ?");
            args.add(r);
        }
        if (a != null) {
            where.append(" AND la.app = ?");
            args.add(a);
        }
        if (o != null) {
            where.append(" AND la.origin = ?");
            args.add(o);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM login_attempts la WHERE " + where, Long.class, args.toArray());
        int p = Math.max(0, page);
        List<Object> rowArgs = new ArrayList<>(args);
        rowArgs.add(PAGE_SIZE);
        rowArgs.add((long) p * PAGE_SIZE);
        List<Map<String, Object>> items = jdbc.query(
                "SELECT la.id, la.created_at, la.email, la.reason, la.app, la.app_version, la.origin, la.handled_at, la.handled_by,"
                        + " la.handled_note, (CASE WHEN la.reason = 'NO_ACCOUNT' THEN (SELECT min(hu.created_at) FROM users hu"
                        + " WHERE lower(hu.email) = la.email AND hu.deleted_at IS NULL AND hu.created_at > la.created_at) END) AS auto_at"
                        + " FROM login_attempts la WHERE " + where + " ORDER BY la.created_at DESC, la.id DESC LIMIT ? OFFSET ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("email", rs.getString("email"));
                    m.put("reason", rs.getString("reason"));
                    m.put("app", rs.getString("app"));
                    m.put("version", rs.getString("app_version"));
                    m.put("origin", rs.getString("origin"));
                    m.put("at", rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC).toString());
                    LocalDateTime hAt = rs.getObject("handled_at", LocalDateTime.class);
                    LocalDateTime autoAt = rs.getObject("auto_at", LocalDateTime.class);
                    String hBy = rs.getString("handled_by");
                    if (hAt == null && autoAt != null) {
                        hAt = autoAt;
                        hBy = "Avtomatik (hesab yaradılıb)";
                    }
                    m.put("handledAt", hAt == null ? null : hAt.toInstant(ZoneOffset.UTC).toString());
                    m.put("handledBy", hAt == null ? null : hBy);
                    m.put("handledNote", rs.getString("handled_note"));
                    m.put("ackedAt", m.get("handledAt"));   // wow v2 names for the same fact
                    m.put("ackedBy", m.get("handledBy"));
                    return m;
                }, rowArgs.toArray());

        hints.enrichLoginAttempts(items);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", f.toString());
        out.put("to", t.toString());
        out.put("page", p);
        out.put("pageSize", PAGE_SIZE);
        out.put("total", total);
        out.put("items", items);
        return out;
    }

    public record HandleRequest(List<Long> ids, String email, Boolean markAsMine, String note) {}

    public record UnhandleRequest(List<Long> ids) {}

    /** Close open attempts by id or by e-mail (last 30 days). markAsMine also relabels them TEST ("this is my device"). */
    @PostMapping("/handle")
    public Map<String, Object> handle(Authentication auth, @RequestBody HandleRequest body) {
        boolean hasIds = body.ids() != null && !body.ids().isEmpty();
        String email = blank(body.email()) == null ? null : body.email().trim().toLowerCase();
        if (!hasIds && email == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids or email required");
        if (hasIds && body.ids().size() > 500) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many ids");
        boolean mine = Boolean.TRUE.equals(body.markAsMine());
        String note = blank(body.note()) == null ? null : body.note().trim();
        if (note != null && note.length() > 255) note = note.substring(0, 255);
        String actor = actor(auth);
        final String finalNote = note;
        String set = "UPDATE login_attempts SET handled_at = COALESCE(handled_at, now()), handled_by = COALESCE(handled_by, ?),"
                + " handled_note = COALESCE(?, handled_note)" + (mine ? ", origin = 'TEST'" : "");
        int n;
        String targetId;
        if (hasIds) {
            Long[] ids = body.ids().toArray(new Long[0]);
            n = jdbc.update(set + " WHERE id = ANY (?)" + (mine ? "" : " AND handled_at IS NULL"), ps -> {
                ps.setString(1, actor);
                ps.setString(2, finalNote);
                ps.setArray(3, ps.getConnection().createArrayOf("bigint", ids));
            });
            targetId = body.ids().stream().limit(10).map(String::valueOf).collect(Collectors.joining(","));
        } else {
            n = jdbc.update(set + " WHERE email = ? AND created_at > now() - interval '30 days'" + (mine ? "" : " AND handled_at IS NULL"),
                    actor, note, email);
            targetId = email;
        }
        audit(actor, mine ? "LOGIN_ATTEMPTS_MARK_MINE" : "LOGIN_ATTEMPTS_HANDLE", targetId,
                n + " cəhd" + (note == null ? "" : ": " + note));
        return Map.of("handled", n);
    }

    /** "Baxdım" on one attempt (wow v2): same as handle by id, 204. Idempotent; an unknown id is 404. */
    @PostMapping("/{id}/ack")
    @org.springframework.web.bind.annotation.ResponseStatus(HttpStatus.NO_CONTENT)
    public void ack(Authentication auth, @org.springframework.web.bind.annotation.PathVariable("id") long id) {
        String actor = actor(auth);
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM login_attempts WHERE id = ?", Integer.class, id);
        if (exists == null || exists == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Giriş cəhdi tapılmadı");
        int n = jdbc.update("UPDATE login_attempts SET handled_at = COALESCE(handled_at, now()), handled_by = COALESCE(handled_by, ?) WHERE id = ?",
                actor, id);
        audit(actor, "LOGIN_ATTEMPTS_HANDLE", String.valueOf(id), n + " cəhd");
    }

    /** Undo a plain "Baxdım": reopens the rows. Rows relabelled TEST by markAsMine are not touched. */
    @PostMapping("/unhandle")
    public Map<String, Object> unhandle(Authentication auth, @RequestBody UnhandleRequest body) {
        if (body.ids() == null || body.ids().isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids required");
        if (body.ids().size() > 500) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "too many ids");
        Long[] ids = body.ids().toArray(new Long[0]);
        int n = jdbc.update("UPDATE login_attempts SET handled_at = NULL, handled_by = NULL, handled_note = NULL"
                + " WHERE id = ANY (?) AND handled_at IS NOT NULL AND origin IS DISTINCT FROM 'TEST'",
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("bigint", ids)));
        audit(actor(auth), "LOGIN_ATTEMPTS_UNHANDLE", body.ids().stream().limit(10).map(String::valueOf).collect(Collectors.joining(",")),
                n + " cəhd yenidən açıldı");
        return Map.of("reopened", n);
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }

    private void audit(String actor, String action, String targetId, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?, ?, 'login_attempt', ?, ?)",
                    actor, action, targetId == null ? null : (targetId.length() > 64 ? targetId.substring(0, 64) : targetId),
                    detail == null ? null : (detail.length() > 500 ? detail.substring(0, 500) : detail));
        } catch (RuntimeException e) {
            log.warn("Could not write audit row for {}: {}", action, e.toString());
        }
    }

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(BAKU).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}

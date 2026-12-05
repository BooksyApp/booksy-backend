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

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Failed sign-ins for the back office (FULL admins only, see AdminAccess). Full e-mail, never an IP. */
@RestController
@RequestMapping("/api/admin/login-attempts")
@PreAuthorize("hasRole('ADMIN')")
public class LoginAttemptAdminController {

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

        StringBuilder where = new StringBuilder("created_at >= ? AND created_at < ?");
        List<Object> args = new ArrayList<>(List.of(utc(f), utc(t.plusDays(1))));
        if (r != null) {
            where.append(" AND reason = ?");
            args.add(r);
        }
        if (a != null) {
            where.append(" AND app = ?");
            args.add(a);
        }
        if (o != null) {
            where.append(" AND origin = ?");
            args.add(o);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*) FROM login_attempts WHERE " + where, Long.class, args.toArray());
        int p = Math.max(0, page);
        List<Object> rowArgs = new ArrayList<>(args);
        rowArgs.add(PAGE_SIZE);
        rowArgs.add((long) p * PAGE_SIZE);
        List<Map<String, Object>> items = jdbc.query(
                "SELECT id, created_at, email, reason, app, app_version, origin FROM login_attempts WHERE " + where
                        + " ORDER BY created_at DESC, id DESC LIMIT ? OFFSET ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getLong("id"));
                    m.put("email", rs.getString("email"));
                    m.put("reason", rs.getString("reason"));
                    m.put("app", rs.getString("app"));
                    m.put("version", rs.getString("app_version"));
                    m.put("origin", rs.getString("origin"));
                    m.put("at", rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC).toString());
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

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(BAKU).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v;
    }
}

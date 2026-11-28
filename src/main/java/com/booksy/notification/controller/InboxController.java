package com.booksy.notification.controller;

import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.notification.api.SalonPushApi;
import com.booksy.notification.service.SalonPushService;

/** The signed-in person's notification inbox and preferences. Auth-only ({@code /api/notifications/**}). */
@RestController
@RequestMapping("/api/notifications")
@RequiredArgsConstructor
public class InboxController {

    private final JdbcTemplate jdbc;
    private final SalonPushService push;

    @GetMapping("/inbox")
    public ResponseEntity<Map<String, Object>> inbox(Authentication auth, @RequestParam(defaultValue = "50") int limit) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        String me = auth.getName().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT n.id, n.business_id AS \"businessId\", b.name AS \"businessName\", n.type, n.title, n.body, n.data, "
                + "n.created_at AS \"createdAt\", n.read_at AS \"readAt\" "
                + "FROM inbox_notifications n LEFT JOIN businesses b ON b.id = n.business_id "
                + "WHERE n.owner_email = ? ORDER BY n.created_at DESC, n.id DESC LIMIT ?", me, Math.min(Math.max(limit, 1), 200));
        // M-13: createdAt is a zone-less wall clock of a UTC server; clients read createdAtInstant (ends in Z).
        for (Map<String, Object> r : rows) {
            if (r.get("createdAt") instanceof java.sql.Timestamp t) r.put("createdAtInstant", com.booksy.platform.web.WireTime.instant(t));
            if (r.get("readAt") instanceof java.sql.Timestamp t) r.put("readAtInstant", com.booksy.platform.web.WireTime.instant(t));
        }
        Long unread = jdbc.queryForObject("SELECT COUNT(*) FROM inbox_notifications WHERE owner_email = ? AND read_at IS NULL", Long.class, me);
        return ResponseEntity.ok(Map.of("unread", unread == null ? 0 : unread, "items", rows));
    }

    @GetMapping("/inbox/unread-count")
    public ResponseEntity<Map<String, Long>> unread(Authentication auth) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM inbox_notifications WHERE owner_email = ? AND read_at IS NULL", Long.class, auth.getName().toLowerCase(Locale.ROOT));
        return ResponseEntity.ok(Map.of("unread", n == null ? 0L : n));
    }

    @PostMapping("/inbox/read")
    public ResponseEntity<Void> readAll(Authentication auth) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        jdbc.update("UPDATE inbox_notifications SET read_at = now() WHERE owner_email = ? AND read_at IS NULL", auth.getName().toLowerCase(Locale.ROOT));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/inbox/{id}/read")
    public ResponseEntity<Void> read(Authentication auth, @PathVariable long id) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        jdbc.update("UPDATE inbox_notifications SET read_at = now() WHERE id = ? AND owner_email = ? AND read_at IS NULL", id, auth.getName().toLowerCase(Locale.ROOT));
        return ResponseEntity.noContent().build();
    }

    public record PrefsBody(List<String> pushOff, List<String> inboxOff, List<String> emailOff, String quietStart, String quietEnd,
                            List<String> staff, Integer stockThreshold) {}

    @GetMapping("/preferences")
    public ResponseEntity<Map<String, Object>> prefs(Authentication auth) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        SalonPushService.Prefs p = push.prefs(auth.getName());
        java.util.LinkedHashMap<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("types", SalonPushApi.TYPES);
        out.put("pushOff", p.push());
        out.put("inboxOff", p.inbox());
        out.put("emailOff", p.email());
        out.put("quietStart", p.quietStart() == null ? null : p.quietStart().toString());
        out.put("quietEnd", p.quietEnd() == null ? null : p.quietEnd().toString());
        out.put("staff", p.staff());
        out.put("stockThreshold", p.stockThreshold());
        return ResponseEntity.ok(out);
    }

    @PutMapping("/preferences")
    public ResponseEntity<Void> save(Authentication auth, @RequestBody PrefsBody b) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        LocalTime qs = parse(b.quietStart()); LocalTime qe = parse(b.quietEnd());
        if ((b.quietStart() != null && !b.quietStart().isBlank() && qs == null) || (b.quietEnd() != null && !b.quietEnd().isBlank() && qe == null))
            return ResponseEntity.badRequest().build();
        if (b.stockThreshold() != null && (b.stockThreshold() < 0 || b.stockThreshold() > 100000)) return ResponseEntity.badRequest().build();
        jdbc.update("INSERT INTO notification_preferences (owner_email, push_disabled, inbox_disabled, email_disabled, quiet_start, quiet_end, staff_filter, stock_threshold, updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?, now()) ON CONFLICT (owner_email) DO UPDATE SET push_disabled = EXCLUDED.push_disabled, "
                + "inbox_disabled = EXCLUDED.inbox_disabled, email_disabled = EXCLUDED.email_disabled, quiet_start = EXCLUDED.quiet_start, "
                + "quiet_end = EXCLUDED.quiet_end, staff_filter = EXCLUDED.staff_filter, stock_threshold = EXCLUDED.stock_threshold, updated_at = now()",
                auth.getName().toLowerCase(Locale.ROOT), types(b.pushOff()), types(b.inboxOff()), types(b.emailOff()),
                qs == null ? null : java.sql.Time.valueOf(qs), qe == null ? null : java.sql.Time.valueOf(qe),
                ids(b.staff()), b.stockThreshold());
        return ResponseEntity.noContent().build();
    }

    private static LocalTime parse(String s) {
        try { return s == null || s.isBlank() ? null : LocalTime.parse(s.length() == 5 ? s : s.substring(0, 5)); } catch (Exception e) { return null; }
    }

    /** Only known event types are stored. */
    private static String types(List<String> l) {
        return l == null ? "" : String.join(",", l.stream().filter(SalonPushApi.TYPES::contains).distinct().toList());
    }

    private static String ids(List<String> l) {
        return l == null ? "" : String.join(",", l.stream().filter(x -> x != null && x.matches("\\d{1,18}")).distinct().toList());
    }
}

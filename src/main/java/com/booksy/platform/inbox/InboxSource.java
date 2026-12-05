package com.booksy.platform.inbox;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.platform.inbox.InboxModels.ActionDef;
import com.booksy.platform.inbox.InboxModels.ActionResult;
import com.booksy.platform.inbox.InboxModels.Actor;
import com.booksy.platform.inbox.InboxModels.Ctx;
import com.booksy.platform.inbox.InboxModels.Extras;
import com.booksy.platform.inbox.InboxModels.Raw;
import com.booksy.platform.inbox.InboxModels.Spec;

/**
 * One work queue of the back office. A source reads its own rows (one query per bucket) and delegates every
 * action to the same service the old page calls; it never carries business logic of its own.
 */
abstract class InboxSource {

    /** Done items stay visible this long. */
    static final String DONE_WINDOW = "14 days";

    protected final JdbcTemplate jdbc;

    InboxSource(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    abstract String type();

    /** The old page's list endpoint (under /api/admin); AdminAccess decides who may read this type. */
    abstract String readPath();

    /** Inner select: must expose src_id (text), created_at, act_at and bucket (OPEN|WAITING|DONE). */
    abstract String inner();

    abstract Raw raw(Map<String, Object> r);

    abstract Extras extras(Raw raw);

    abstract ActionResult perform(Raw raw, String key, String reason, String note, Actor actor);

    // ---- generic reads ------------------------------------------------------------------------------------

    private static String pred(String bucket) {
        return switch (bucket) {
            case "OPEN" -> "x.bucket = 'OPEN'";
            case "WAITING" -> "x.bucket = 'WAITING'";
            case "DONE" -> "x.bucket = 'DONE' AND x.act_at > now() - interval '" + DONE_WINDOW + "'";
            default -> "x.bucket <> 'OPEN' AND (x.bucket = 'WAITING' OR x.act_at > now() - interval '" + DONE_WINDOW + "')";
        };
    }

    List<Raw> load(String bucket, int limit) {
        String order = "OPEN".equals(bucket) ? "ASC" : "DESC";
        List<Raw> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT * FROM (" + inner() + ") x WHERE " + pred(bucket)
                + " ORDER BY x.created_at " + order + " LIMIT ?", limit)) {
            Raw w = raw(r);
            w.type = type();
            out.add(w);
        }
        return out;
    }

    Optional<Raw> one(String sourceId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM (" + inner() + ") x WHERE x.src_id = ?", sourceId);
        if (rows.isEmpty()) return Optional.empty();
        Raw w = raw(rows.get(0));
        w.type = type();
        return Optional.of(w);
    }

    // ---- helpers shared by the sources --------------------------------------------------------------------

    static Instant inst(Object o) {
        if (o == null) return null;
        if (o instanceof Timestamp t) return t.toInstant();
        if (o instanceof OffsetDateTime t) return t.toInstant();
        if (o instanceof LocalDateTime t) return t.toInstant(ZoneOffset.UTC);
        if (o instanceof java.util.Date d) return d.toInstant();
        return null;
    }

    static String s(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    static Long l(Object o) {
        return o instanceof Number n ? Long.valueOf(n.longValue()) : null;
    }

    static boolean b(Object o) {
        return Boolean.TRUE.equals(o);
    }

    static String clip(String v, int max) {
        if (v == null) return null;
        String t = v.strip().replaceAll("\\s+", " ");
        return t.length() <= max ? t : t.substring(0, max - 1) + "…";
    }

    static String or(String v, String dash) {
        return v == null || v.isBlank() ? dash : v;
    }

    static ActionDef def(String key, String label, boolean danger, boolean needsReason, boolean needsNote) {
        return new ActionDef(key, label, danger, needsReason, needsNote);
    }

    static Spec spec(String key, String label, boolean danger, boolean needsReason, boolean needsNote, String method, String path) {
        return new Spec(def(key, label, danger, needsReason, needsNote), method, path);
    }

    static void next(Raw w, String key, String label) {
        w.nextKey = key;
        w.nextLabel = label;
    }

    static ActionResult ok(String message) {
        return new ActionResult(true, message);
    }

    /** The last admin_audit rows about this item (any type-prefixed action), newest first. */
    List<Map<String, Object>> auditHistory(String targetType, String targetId, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList("SELECT actor_email, action, detail, created_at FROM admin_audit "
                + "WHERE target_type = ? AND target_id = ? ORDER BY id DESC LIMIT ?", targetType, targetId, limit)) {
            Map<String, Object> m = new java.util.LinkedHashMap<>();
            m.put("at", inst(r.get("created_at")));
            m.put("actor", r.get("actor_email"));
            m.put("action", r.get("action"));
            m.put("detail", r.get("detail"));
            out.add(m);
        }
        return out;
    }

    /** Account state, last 3 events and the open tickets of the same person. */
    List<Ctx> accountContext(Long userId, String email) {
        List<Ctx> c = new ArrayList<>();
        try {
            List<Map<String, Object>> u = userId != null
                    ? jdbc.queryForList("SELECT id, email, role, is_active, email_verified, locked_until, created_at FROM users WHERE id = ?", userId)
                    : email == null ? List.of()
                    : jdbc.queryForList("SELECT id, email, role, is_active, email_verified, locked_until, created_at FROM users "
                            + "WHERE lower(email) = lower(?) LIMIT 1", email);
            if (u.isEmpty()) {
                if (email != null) c.add(new Ctx("Hesab", "Qeydiyyatlı hesab tapılmadı"));
            } else {
                Map<String, Object> r = u.get(0);
                String mail = s(r.get("email"));
                boolean active = !Boolean.FALSE.equals(r.get("is_active"));
                Instant lock = inst(r.get("locked_until"));
                String state = !active ? "bloklanıb" : lock != null && lock.isAfter(Instant.now()) ? "müvəqqəti kilidlənib" : "aktiv";
                c.add(new Ctx("Hesab", state + " · " + or(s(r.get("role")), "?") + " · e-poçt "
                        + (b(r.get("email_verified")) ? "təsdiqlənib" : "təsdiqlənməyib")));
                if (inst(r.get("created_at")) != null) c.add(new Ctx("Qeydiyyat", inst(r.get("created_at")).toString()));
                Long bookings = jdbc.queryForObject("SELECT COUNT(*) FROM appointments WHERE lower(client_email) = lower(?)", Long.class, mail);
                Long tickets = jdbc.queryForObject("SELECT COUNT(*) FROM support_tickets WHERE lower(email) = lower(?) "
                        + "AND status IN ('NEW','OPEN','WAITING_ON_USER')", Long.class, mail);
                c.add(new Ctx("Rezervasiyalar", String.valueOf(bookings == null ? 0 : bookings)));
                c.add(new Ctx("Açıq biletlər", String.valueOf(tickets == null ? 0 : tickets)));
                List<Map<String, Object>> ev = jdbc.queryForList("SELECT action, created_at FROM admin_audit WHERE target_type = 'user' "
                        + "AND target_id = ? ORDER BY id DESC LIMIT 3", String.valueOf(r.get("id")));
                for (Map<String, Object> e : ev) c.add(new Ctx("Son hadisə", inst(e.get("created_at")) + " · " + e.get("action")));
            }
        } catch (Exception e) {
            c.add(new Ctx("Hesab", "Məlumat oxunmadı"));
        }
        return c;
    }

    List<Ctx> businessContext(Long businessId) {
        List<Ctx> c = new ArrayList<>();
        if (businessId == null) return c;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT b.name, b.approval_status, b.verification_status, b.suspended_at, "
                    + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id AND a.created_at > now() - interval '30 days') AS bk30 "
                    + "FROM businesses b WHERE b.id = ?", businessId);
            if (rows.isEmpty()) return c;
            Map<String, Object> r = rows.get(0);
            c.add(new Ctx("Salon", or(s(r.get("name")), "-") + (r.get("suspended_at") != null ? " · dayandırılıb" : "")));
            c.add(new Ctx("Təsdiq / nişan", or(s(r.get("approval_status")), "-") + " / " + or(s(r.get("verification_status")), "-")));
            c.add(new Ctx("Rezervasiyalar (30 gün)", String.valueOf(r.get("bk30"))));
        } catch (Exception e) {
            c.add(new Ctx("Salon", "Məlumat oxunmadı"));
        }
        return c;
    }
}

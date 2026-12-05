package com.booksy.platform.admin;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ops.SalonReadinessService;

/**
 * Read models for the "Wow və detal" detail sheets: salon life timeline, salon ratings, one salon's daily bookings
 * and a person's recent events. Everything is built from rows that already exist; nothing here writes.
 */
@Service
public class AdminWowService {

    private static final Logger log = LoggerFactory.getLogger(AdminWowService.class);
    static final int TIMELINE_MAX = 60;
    static final int PEOPLE_MAX = 300;

    private final JdbcTemplate jdbc;
    private final AdminListsService lists;
    private final SalonReadinessService readiness;

    public AdminWowService(JdbcTemplate jdbc, AdminListsService lists, SalonReadinessService readiness) {
        this.jdbc = jdbc;
        this.lists = lists;
        this.readiness = readiness;
    }

    private record Ev(LocalDateTime at, String kind, String text, String tone) {}

    private static LocalDateTime ts(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    private static void add(List<Ev> out, LocalDateTime at, String kind, String text) {
        if (at != null) out.add(new Ev(at, kind, text, null));
    }

    private static String clip(String s, int n) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() > n ? t.substring(0, n - 1) + "…" : t;
    }

    // ------------------------------------------------------------------ salon timeline

    static String auditText(String action, String detail, String actor) {
        String a = action == null ? "" : action;
        String base = switch (a) {
            case "business.suspend" -> "Salon dayandırıldı";
            case "business.unsuspend", "business.restore" -> "Salon yenidən açıldı";
            case "business.verification" -> "Təsdiq nişanı dəyişdi";
            case "business.update" -> "Salon məlumatı admin tərəfindən dəyişdirildi";
            case "salon.remind" -> "Sahibə xatırlatma göndərildi";
            case "business.promote", "business.feature" -> "Salon önə çəkildi";
            case "staff.create" -> "Admin işçi əlavə etdi";
            case "staff.update" -> "Admin işçini dəyişdi";
            case "staff.deactivate" -> "Admin işçini deaktiv etdi";
            case "service.create" -> "Admin xidmət əlavə etdi";
            case "service.update" -> "Admin xidməti dəyişdi";
            case "service.delete" -> "Admin xidməti sildi";
            default -> a;
        };
        String d = clip(detail, 120);
        return base + (d.isEmpty() ? "" : ": " + d) + (actor == null || actor.isBlank() ? "" : " (" + actor + ")");
    }

    /** [{at,kind,text}] newest first, at most 60. Kinds: CREATED APPROVED ASSISTED SERVICE STAFF HOURS BOOKING ADMIN BILLING BOOKABLE. */
    public List<Map<String, Object>> salonTimeline(long businessId, String publicId) {
        List<Ev> evs = new ArrayList<>();
        Map<String, Object> b;
        try {
            b = jdbc.queryForMap("SELECT name, created_at, approval_status, approved_at, approved_by, rejected_at, rejected_reason "
                    + "FROM businesses WHERE id = ?", businessId);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon tapılmadı");
        }
        add(evs, ts((Timestamp) b.get("created_at")), "CREATED", "Salon yaradıldı");
        add(evs, ts((Timestamp) b.get("approved_at")), "APPROVED", "Müraciət təsdiqləndi"
                + (b.get("approved_by") == null ? "" : " (" + b.get("approved_by") + ")"));
        add(evs, ts((Timestamp) b.get("rejected_at")), "APPROVED", "Müraciət rədd edildi"
                + (b.get("rejected_reason") == null ? "" : ": " + clip(String.valueOf(b.get("rejected_reason")), 120)));

        guard("assisted", () -> jdbc.query("SELECT created_at, created_by_email, claimed_at, revoked_at FROM assisted_salons WHERE business_id = ?",
                rs -> {
                    add(evs, ts(rs.getTimestamp("created_at")), "ASSISTED", "Köməkli salon yaradıldı"
                            + (rs.getString("created_by_email") == null ? "" : " (" + rs.getString("created_by_email") + ")"));
                    add(evs, ts(rs.getTimestamp("claimed_at")), "ASSISTED", "Sahib hesabı götürdü");
                    add(evs, ts(rs.getTimestamp("revoked_at")), "ASSISTED", "Köməkli dəvət ləğv edildi");
                }, businessId));

        guard("service", () -> jdbc.query("SELECT created_at, name FROM services WHERE business_id = ? ORDER BY created_at, id LIMIT 1",
                rs -> { add(evs, ts(rs.getTimestamp("created_at")), "SERVICE", "İlk xidmət əlavə olundu: " + clip(rs.getString("name"), 60)); },
                businessId));
        guard("staff", () -> jdbc.query("SELECT created_at FROM staff WHERE business_id = ? AND COALESCE(role, 'STAFF') <> 'OWNER' "
                        + "ORDER BY created_at, id LIMIT 1",
                rs -> { add(evs, ts(rs.getTimestamp("created_at")), "STAFF", "İlk işçi əlavə olundu"); }, businessId));
        guard("hours", () -> jdbc.query("SELECT MIN(created_at) AS at FROM business_hours WHERE business_id = ? AND is_enabled = TRUE",
                rs -> { add(evs, ts(rs.getTimestamp("at")), "HOURS", "İş saatları təyin olundu"); }, businessId));
        guard("booking", () -> jdbc.query("SELECT created_at FROM appointments WHERE business_id = ? ORDER BY created_at, id LIMIT 1",
                rs -> { add(evs, ts(rs.getTimestamp("created_at")), "BOOKING", "İlk rezerv gəldi"); }, businessId));

        guard("subscription", () -> jdbc.query("SELECT plan_key, status, created_at, updated_at, trial_end, cancel_at_period_end "
                        + "FROM business_subscriptions WHERE business_id = ?",
                rs -> {
                    LocalDateTime c = ts(rs.getTimestamp("created_at"));
                    LocalDateTime u = ts(rs.getTimestamp("updated_at"));
                    add(evs, c, "BILLING", "Abunə yaradıldı" + (rs.getString("plan_key") == null ? "" : " (" + rs.getString("plan_key") + ")"));
                    if (u != null && c != null && u.isAfter(c.plusMinutes(1))) {
                        add(evs, u, "BILLING", "Abunə yeniləndi: " + rs.getString("status")
                                + (rs.getBoolean("cancel_at_period_end") ? " (dövrün sonunda bitəcək)" : ""));
                    }
                }, businessId));

        guard("audit", () -> jdbc.query("SELECT actor_email, action, detail, created_at FROM admin_audit "
                        + "WHERE target_type IN ('business', 'businesses', 'salon') AND target_id IN (?, ?) "
                        + "ORDER BY created_at DESC LIMIT 40",
                rs -> {
                    String action = rs.getString("action");
                    boolean billing = action != null && (action.startsWith("subscription") || action.startsWith("billing"));
                    add(evs, ts(rs.getTimestamp("created_at")), billing ? "BILLING" : "ADMIN",
                            auditText(action, rs.getString("detail"), rs.getString("actor_email")));
                }, String.valueOf(businessId), publicId));

        // Only the present is known: the moment the last blocking check turned green is not recorded.
        guard("readiness", () -> {
            if (Boolean.TRUE.equals(readiness.one(businessId).get("canTakeBookings"))) {
                add(evs, LocalDateTime.now(), "BOOKABLE", "Salon indi rezerv qəbul edə bilir");
            }
        });

        evs.sort(Comparator.comparing(Ev::at).reversed());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Ev e : evs) {
            if (out.size() >= TIMELINE_MAX) break;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", e.at().toString());
            m.put("kind", e.kind());
            m.put("text", e.text());
            out.add(m);
        }
        return out;
    }

    /** A source that fails (missing table on an old schema, etc.) only drops its own events. */
    private void guard(String what, Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            log.warn("Admin timeline source '{}' skipped: {}", what, e.toString());
        }
    }

    // ------------------------------------------------------------------ salon daily bookings + ratings

    /** Same daily logic as the platform list (zero-filled, Baku day), for one salon (test salons included). */
    public List<Map<String, Object>> salonBookingsDaily(long businessId, int days) {
        if (days < 1 || days > AdminListsService.MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days 1 ilə " + AdminListsService.MAX_DAYS + " arasında olmalıdır");
        }
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE id = ?", Integer.class, businessId);
        if (exists == null || exists == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon tapılmadı");
        LocalDate to = LocalDate.now(AdminListsService.BAKU);
        return lists.bookingsDaily(to.minusDays(days - 1L).toString(), to.toString(), businessId, true);
    }

    /** {average:number|null, count, distribution:{"1".."5"}} over visible (not hidden) reviews. */
    public Map<String, Object> salonRatings(long businessId) {
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE id = ?", Integer.class, businessId);
        if (exists == null || exists == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon tapılmadı");
        Map<String, Object> dist = new LinkedHashMap<>();
        for (int i = 1; i <= 5; i++) dist.put(String.valueOf(i), 0);
        long[] sum = {0};
        int[] count = {0};
        jdbc.query("SELECT rating, COUNT(*) AS n FROM reviews WHERE business_id = ? AND COALESCE(hidden, FALSE) = FALSE "
                + "AND rating BETWEEN 1 AND 5 GROUP BY rating", rs -> {
            int r = rs.getInt("rating");
            int n = rs.getInt("n");
            dist.put(String.valueOf(r), n);
            sum[0] += (long) r * n;
            count[0] += n;
        }, businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("average", count[0] == 0 ? null : Math.round(sum[0] * 100.0 / count[0]) / 100.0);
        out.put("count", count[0]);
        out.put("distribution", dist);
        return out;
    }

    // ------------------------------------------------------------------ person events

    /** [{at,kind,text,tone}] newest first. Kinds: LOGIN_FAILED BOOKING TICKET ADMIN SIGNUP. Tone: ok | warn | bad | info. */
    public List<Map<String, Object>> personEvents(long userId, int days) {
        if (days < 1 || days > AdminListsService.MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days 1 ilə " + AdminListsService.MAX_DAYS + " arasında olmalıdır");
        }
        List<Map<String, Object>> u = jdbc.queryForList("SELECT email, created_at FROM users WHERE id = ? AND deleted_at IS NULL", userId);
        if (u.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "İstifadəçi tapılmadı");
        String email = u.get(0).get("email") == null ? null : String.valueOf(u.get(0).get("email")).trim().toLowerCase();
        List<Ev> evs = new ArrayList<>();

        LocalDateTime created = ts((Timestamp) u.get(0).get("created_at"));
        if (created != null && created.isAfter(LocalDateTime.now().minusDays(days))) {
            evs.add(new Ev(created, "SIGNUP", "Hesab yaradıldı", "ok"));
        }
        if (email != null) {
            guard("login", () -> jdbc.query("SELECT created_at, reason FROM login_attempts WHERE lower(email) = ? AND created_at >= now() - make_interval(days => ?) "
                    + "ORDER BY created_at DESC LIMIT 100", rs -> {
                evs.add(new Ev(ts(rs.getTimestamp("created_at")), "LOGIN_FAILED",
                        "Giriş alınmadı: " + loginReason(rs.getString("reason")), "bad"));
            }, email, days));
            guard("booking", () -> jdbc.query("SELECT a.created_at, a.status, a.service_name, b.name AS biz FROM appointments a "
                    + "LEFT JOIN businesses b ON b.id = a.business_id WHERE lower(a.client_email) = ? AND a.created_at >= now() - make_interval(days => ?) "
                    + "ORDER BY a.created_at DESC LIMIT 100", rs -> {
                String st = rs.getString("status");
                evs.add(new Ev(ts(rs.getTimestamp("created_at")), "BOOKING",
                        "Rezerv: " + clip(rs.getString("biz"), 60)
                                + (rs.getString("service_name") == null ? "" : " / " + clip(rs.getString("service_name"), 60))
                                + " (" + st + ")", bookingTone(st)));
            }, email, days));
        }
        guard("ticket", () -> jdbc.query("SELECT created_at, subject, status FROM support_tickets WHERE (user_id = ? OR lower(email) = ?) "
                + "AND created_at >= now() - make_interval(days => ?) ORDER BY created_at DESC LIMIT 50", rs -> {
            evs.add(new Ev(ts(rs.getTimestamp("created_at")), "TICKET",
                    "Sorğu: " + clip(rs.getString("subject"), 80) + " (" + rs.getString("status") + ")", "info"));
        }, userId, email == null ? "" : email, days));
        guard("audit", () -> jdbc.query("SELECT created_at, actor_email, action, detail FROM admin_audit WHERE target_type = 'user' "
                + "AND target_id = ? AND created_at >= now() - make_interval(days => ?) ORDER BY created_at DESC LIMIT 50", rs -> {
            String d = clip(rs.getString("detail"), 100);
            evs.add(new Ev(ts(rs.getTimestamp("created_at")), "ADMIN",
                    "Admin: " + rs.getString("action") + (d.isEmpty() ? "" : " (" + d + ")") + " · " + rs.getString("actor_email"), "info"));
        }, String.valueOf(userId), days));

        evs.removeIf(e -> e.at() == null);
        evs.sort(Comparator.comparing(Ev::at).reversed());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Ev e : evs) {
            if (out.size() >= PEOPLE_MAX) break;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("at", e.at().toString());
            m.put("kind", e.kind());
            m.put("text", e.text());
            m.put("tone", e.tone());
            out.add(m);
        }
        return out;
    }

    static String bookingTone(String st) {
        if (st == null) return "info";
        return switch (st) {
            case "CANCELLED", "NO_SHOW" -> "warn";
            case "COMPLETED", "CONFIRMED" -> "ok";
            default -> "info";
        };
    }

    static String loginReason(String r) {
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
}

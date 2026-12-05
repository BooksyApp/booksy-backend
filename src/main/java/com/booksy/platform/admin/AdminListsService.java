package com.booksy.platform.admin;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.ops.SalonReadinessService;
import com.booksy.staff.api.StaffInviteApi;

/**
 * Extra read/write support for the redesigned back-office list pages (salons, bookings, customers, team).
 * Reads are single batch queries per page (no N+1). Every write is recorded in admin_audit; the two rate limits
 * (invite resend 10 min, salon reminder 24 h) are read back from that same audit trail, so they survive restarts
 * and need no table of their own.
 */
@Service
public class AdminListsService {

    private static final Logger log = LoggerFactory.getLogger(AdminListsService.class);
    static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    static final int MAX_DAYS = 120;
    private static final int READINESS_CHUNK = 100;

    private final JdbcTemplate jdbc;
    private final SalonReadinessService readiness;
    private final StaffInviteApi staffInvites;
    private final PlatformMessageApi messages;

    public AdminListsService(JdbcTemplate jdbc, SalonReadinessService readiness, StaffInviteApi staffInvites,
                             PlatformMessageApi messages) {
        this.jdbc = jdbc;
        this.readiness = readiness;
        this.staffInvites = staffInvites;
        this.messages = messages;
    }

    // ------------------------------------------------------------------ helpers

    private static String iso(Object t) {
        if (t == null) return null;
        if (t instanceof Timestamp ts) return ts.toLocalDateTime().toString();
        if (t instanceof java.sql.Date d) return d.toLocalDate().toString();
        if (t instanceof LocalDateTime l) return l.toString();
        return String.valueOf(t);
    }

    private static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    private static List<Long> idsOf(List<Map<String, Object>> rows, String key) {
        Set<Long> ids = new LinkedHashSet<>();
        for (Map<String, Object> r : rows) {
            Object v = r.get(key);
            if (v instanceof Number n) ids.add(n.longValue());
        }
        return new ArrayList<>(ids);
    }

    /** Never lets a failed audit write take the action down; clips to the column limits. */
    void audit(String actor, String action, String targetType, String targetId, String detail) {
        if (detail != null && detail.length() > 480) detail = detail.substring(0, 477) + "...";
        if (action != null && action.length() > 64) action = action.substring(0, 64);
        if (targetId != null && targetId.length() > 64) targetId = targetId.substring(0, 64);
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?,?,?,?,?)",
                    actor, action, targetType, targetId, detail);
        } catch (Exception e) {
            log.warn("Could not write audit row for {} {}: {}", action, targetId, e.toString());
        }
    }

    private boolean doneRecently(String action, String targetId, int minutes) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action = ? AND target_id = ? "
                + "AND created_at > NOW() - make_interval(mins => ?)", Integer.class, action, targetId, minutes);
        return n != null && n > 0;
    }

    // ------------------------------------------------------------------ 1. salon rows

    /**
     * Adds, to each /admin/businesses row: {@code district}, {@code lastActivityAt} (ISO, null when never),
     * {@code bookings30d} (camelCase alias of bookings_30d) and {@code readiness:{score,canTakeBookings,blockers,missing}}.
     * lastActivityAt = the latest of: any booking of the salon created/updated (idx_appointments_biz_updated), any
     * team-member row edited (staff.updated_at) and the owner's last sign-in or token refresh (refresh_tokens).
     * Existing keys are untouched.
     */
    public void enrichBusinesses(List<Map<String, Object>> rows) {
        List<Long> ids = idsOf(rows, "id");
        if (ids.isEmpty()) return;
        Map<Long, Map<String, Object>> extra = new HashMap<>();
        jdbc.query("SELECT b.id, b.district, GREATEST("
                + "(SELECT MAX(a.updated_at) FROM appointments a WHERE a.business_id = b.id), "
                + "(SELECT MAX(s.updated_at) FROM staff s WHERE s.business_id = b.id), "
                + "(SELECT MAX(rt.created_at) FROM refresh_tokens rt WHERE rt.user_id = b.owner_id)) AS last_activity "
                + "FROM businesses b WHERE b.id IN (" + placeholders(ids.size()) + ")",
                rs -> {
                    Map<String, Object> m = new HashMap<>();
                    String d = rs.getString("district");
                    m.put("district", d == null || d.isBlank() ? null : d.trim());
                    m.put("lastActivityAt", iso(rs.getTimestamp("last_activity")));
                    extra.put(rs.getLong("id"), m);
                }, ids.toArray());

        Map<Long, Map<String, Object>> ready = new HashMap<>();
        for (int i = 0; i < ids.size(); i += READINESS_CHUNK) {
            for (Map<String, Object> r : readiness.many(ids.subList(i, Math.min(ids.size(), i + READINESS_CHUNK)))) {
                Map<String, Object> o = new LinkedHashMap<>();
                o.put("score", r.get("score"));
                o.put("canTakeBookings", r.get("canTakeBookings"));
                o.put("blockers", r.get("blockers"));
                List<String> missing = new ArrayList<>();
                for (Object c : (List<?>) r.get("checks")) {
                    Map<?, ?> cm = (Map<?, ?>) c;
                    if (Boolean.FALSE.equals(cm.get("ok"))) missing.add(String.valueOf(cm.get("key")));
                }
                o.put("missing", missing);
                ready.put(((Number) r.get("businessId")).longValue(), o);
            }
        }
        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            Map<String, Object> e = extra.get(id);
            row.put("district", e == null ? null : e.get("district"));
            row.put("lastActivityAt", e == null ? null : e.get("lastActivityAt"));
            row.put("bookings30d", row.get("bookings_30d"));
            row.put("readiness", ready.get(id));
        }
    }

    // ------------------------------------------------------------------ 2. bookings daily + stale

    private static LocalDate parseDate(String s, String name) {
        try {
            return LocalDate.parse(s == null ? "" : s.trim());
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, name + " tarixi YYYY-MM-DD formatında olmalıdır");
        }
    }

    /** One row per day from..to inclusive (zero-filled), appointment_date is the salon-local (Baku) day. */
    public List<Map<String, Object>> bookingsDaily(String from, String to, Long businessId, boolean includeTest) {
        LocalDate f = parseDate(from, "from");
        LocalDate t = parseDate(to, "to");
        if (t.isBefore(f)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "to tarixi from-dan əvvəl ola bilməz");
        if (Duration.between(f.atStartOfDay(), t.atStartOfDay()).toDays() + 1 > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ən çox " + MAX_DAYS + " gün seçmək olar");
        }
        StringBuilder join = new StringBuilder("appointments a JOIN businesses b ON b.id = a.business_id");
        List<Object> args = new ArrayList<>();
        args.add(java.sql.Date.valueOf(f));
        args.add(java.sql.Date.valueOf(t));
        if (!includeTest) join.append(" AND COALESCE(b.is_test, FALSE) = FALSE");
        if (businessId != null) {
            join.append(" AND a.business_id = ?");
            args.add(businessId);
        }
        return jdbc.query("SELECT d.day, COUNT(a.id) AS total, "
                + "COUNT(a.id) FILTER (WHERE a.status = 'CONFIRMED') AS confirmed, "
                + "COUNT(a.id) FILTER (WHERE a.status = 'CANCELLED') AS cancelled, "
                + "COUNT(a.id) FILTER (WHERE a.status = 'NO_SHOW') AS no_show, "
                + "COUNT(a.id) FILTER (WHERE a.status = 'COMPLETED') AS completed "
                + "FROM (SELECT g::date AS day FROM generate_series(CAST(? AS date), CAST(? AS date), interval '1 day') g) d "
                + "LEFT JOIN (" + join + ") ON a.appointment_date = d.day GROUP BY d.day ORDER BY d.day",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("date", rs.getDate("day").toLocalDate().toString());
                    m.put("total", rs.getLong("total"));
                    m.put("confirmed", rs.getLong("confirmed"));
                    m.put("cancelled", rs.getLong("cancelled"));
                    m.put("noShow", rs.getLong("no_show"));
                    m.put("completed", rs.getLong("completed"));
                    return m;
                }, args.toArray());
    }

    /** CONFIRMED bookings that started more than 3 hours ago (Baku time): the salon never wrote the outcome. */
    public List<Map<String, Object>> staleConfirmed(int limit, boolean includeTest) {
        int lim = Math.min(Math.max(limit, 1), 200);
        return jdbc.query("SELECT a.public_id, a.appointment_date, a.start_time, a.status, a.client_name, a.client_email, "
                + "COALESCE(s.name, a.service_name) AS service_name, st.name AS staff_name, "
                + "b.public_id AS biz_pid, b.name AS biz_name "
                + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "LEFT JOIN services s ON s.id = a.service_id LEFT JOIN staff st ON st.id = a.staff_id "
                + "WHERE a.status = 'CONFIRMED' "
                + "AND (a.appointment_date + a.start_time) < ((NOW() AT TIME ZONE 'Asia/Baku') - INTERVAL '3 hours') "
                + (includeTest ? "" : "AND COALESCE(b.is_test, FALSE) = FALSE ")
                + "ORDER BY a.appointment_date DESC, a.start_time DESC LIMIT ?",
                (rs, i) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", String.valueOf(rs.getObject("public_id")));
                    m.put("date", rs.getDate("appointment_date").toLocalDate().toString());
                    m.put("startTime", rs.getTime("start_time").toLocalTime().toString());
                    m.put("status", rs.getString("status"));
                    m.put("businessId", String.valueOf(rs.getObject("biz_pid")));
                    m.put("businessName", rs.getString("biz_name"));
                    m.put("customerName", rs.getString("client_name"));
                    m.put("customerEmail", rs.getString("client_email"));
                    m.put("serviceName", rs.getString("service_name"));
                    m.put("staffName", rs.getString("staff_name"));
                    return m;
                }, lim);
    }

    // ------------------------------------------------------------------ 3. booking timeline

    private static void ev(List<Map<String, Object>> out, Object at, String kind, String text, String by) {
        if (at == null) return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("at", iso(at));
        m.put("kind", kind);
        m.put("text", text);
        m.put("by", by);
        out.add(m);
    }

    /** Built from what is recorded: booking row, notification_log, admin_audit, sales, prepayments, payment links. */
    public Map<String, Object> bookingEvents(long id) {
        Map<String, Object> a;
        try {
            a = jdbc.queryForMap("SELECT * FROM appointments WHERE id = ?", id);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Rezerv tapılmadı");
        }
        String publicId = String.valueOf(a.get("public_id"));
        List<Map<String, Object>> out = new ArrayList<>();

        String source = a.get("booking_source") == null ? null : String.valueOf(a.get("booking_source"));
        ev(out, a.get("created_at"), "CREATED", "Rezerv yaradıldı" + (source == null ? "" : " (mənbə: " + source + ")"),
                source != null && source.equalsIgnoreCase("MANUAL") ? "salon" : "müştəri");
        if (a.get("deposit_requested_at") != null) {
            ev(out, a.get("deposit_requested_at"), "PAYMENT", "Depozit tələb olundu", "sistem");
        }
        ev(out, a.get("whatsapp_reminder_sent_at"), "NOTIFICATION", "WhatsApp xatırlatması göndərildi", "sistem");
        ev(out, a.get("late_noted_at"), "NOTE",
                "Gecikmə qeyd olundu" + (a.get("late_minutes") == null ? "" : " (" + a.get("late_minutes") + " dəq)"), "salon");
        ev(out, a.get("override_at"), "NOTE", "Qaydadan istisna ilə yazıldı"
                + (a.get("override_reason") == null ? "" : ": " + a.get("override_reason")),
                a.get("override_by_name") == null ? "salon" : String.valueOf(a.get("override_by_name")));
        ev(out, a.get("deposit_forfeited_at"), "PAYMENT", "Depozit itirildi"
                + (a.get("deposit_forfeit_reason") == null ? "" : ": " + a.get("deposit_forfeit_reason")), "sistem");
        String cancelledBy = a.get("cancelled_by") == null ? null : String.valueOf(a.get("cancelled_by"));
        ev(out, a.get("cancelled_at"), "CANCELLED", "Rezerv ləğv edildi"
                + (a.get("cancellation_reason") == null ? "" : " (səbəb: " + a.get("cancellation_reason") + ")"),
                cancelledBy == null ? null : cancelledBy.toLowerCase());

        jdbc.query("SELECT type, status, channel, subject, created_at FROM notification_log WHERE booking_id = ? "
                + "ORDER BY created_at LIMIT 100",
                rs -> {
                    String st = rs.getString("status");
                    String subj = rs.getString("subject");
                    ev(out, rs.getTimestamp("created_at"), "NOTIFICATION",
                            rs.getString("type") + " (" + rs.getString("channel") + ") – "
                                    + ("SENT".equals(st) ? "göndərildi" : "FAILED".equals(st) ? "göndərilmədi" : st)
                                    + (subj == null || subj.isBlank() ? "" : ": " + subj),
                            "sistem");
                }, id);

        jdbc.query("SELECT actor_email, action, detail, created_at FROM admin_audit "
                + "WHERE target_type IN ('booking', 'appointment') AND target_id IN (?, ?) ORDER BY created_at LIMIT 100",
                rs -> {
                    String d = rs.getString("detail");
                    ev(out, rs.getTimestamp("created_at"), "ADMIN",
                            rs.getString("action") + (d == null || d.isBlank() ? "" : ": " + d),
                            rs.getString("actor_email"));
                }, String.valueOf(id), publicId);

        jdbc.query("SELECT created_at, total, payment_method, status FROM sales WHERE appointment_id = ? "
                + "ORDER BY created_at LIMIT 20",
                rs -> {
                    ev(out, rs.getTimestamp("created_at"), "PAYMENT", "Satış yazıldı: " + rs.getBigDecimal("total")
                            + " (" + rs.getString("payment_method") + ", " + rs.getString("status") + ")", "salon");
                }, id);
        jdbc.query("SELECT created_at, amount, refunded_at FROM appointment_prepayments WHERE appointment_id = ? "
                + "ORDER BY created_at LIMIT 20",
                rs -> {
                    ev(out, rs.getTimestamp("created_at"), "PAYMENT",
                            "Hədiyyə kartı ilə ön ödəniş: " + rs.getBigDecimal("amount"), "müştəri");
                    ev(out, rs.getTimestamp("refunded_at"), "PAYMENT",
                            "Ön ödəniş geri qaytarıldı: " + rs.getBigDecimal("amount"), "sistem");
                }, id);
        jdbc.query("SELECT created_at, paid_at, status, amount, currency FROM payment_links WHERE appointment_id = ? "
                + "ORDER BY created_at LIMIT 20",
                rs -> {
                    ev(out, rs.getTimestamp("created_at"), "PAYMENT", "Ödəniş linki yaradıldı: " + rs.getBigDecimal("amount")
                            + " " + rs.getString("currency"), "salon");
                    ev(out, rs.getTimestamp("paid_at"), "PAYMENT", "Ödəniş linki ödənildi", "müştəri");
                }, id);

        // Status changes since V455 (appointment_status_events); older bookings only have their current status.
        try {
            jdbc.query("SELECT at, from_status, to_status, by FROM appointment_status_events WHERE appointment_id = ? "
                    + "ORDER BY at, id LIMIT 100",
                    rs -> {
                        String from = rs.getString("from_status");
                        String by = rs.getString("by");
                        ev(out, rs.getTimestamp("at"), "STATUS", "Status dəyişdi: " + (from == null ? "?" : from)
                                + " → " + rs.getString("to_status"), by == null || by.isBlank() ? "bilinmir" : by);
                    }, id);
        } catch (RuntimeException e) {
            log.warn("Status events unreadable for booking {}: {}", id, e.toString());
        }

        out.sort(Comparator.comparing(m -> String.valueOf(m.get("at"))));
        List<String> notes = List.of(
                "Köhnə rezervlər üçün status tarixçəsi yoxdur: təsdiq, tamamlandı və gəlmədi anları yalnız dəyişiklik qeydə başlayandan sonra göstərilir.",
                "Yaradılma, ləğv, bildirişlər, ödənişlər, admin düzəlişləri və (yeni rezervlər üçün) status dəyişiklikləri göstərilir.");
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("events", out);
        res.put("notes", notes);
        return res;
    }

    // ------------------------------------------------------------------ 4. customer fields

    /** Adds lockedUntil, failedLoginCount, emailVerified, lastLoginAttemptAt, lastBookingAt, bookingsCount to list rows. */
    public void enrichCustomers(List<Map<String, Object>> rows) {
        List<Long> ids = idsOf(rows, "id");
        if (ids.isEmpty()) return;
        String in = placeholders(ids.size());
        Map<Long, Map<String, Object>> u = new HashMap<>();
        jdbc.query("SELECT id, locked_until, failed_login_count, email_verified FROM users WHERE id IN (" + in + ")",
                rs -> {
                    Map<String, Object> m = new HashMap<>();
                    m.put("lockedUntil", iso(rs.getTimestamp("locked_until")));
                    m.put("failedLoginCount", rs.getInt("failed_login_count"));
                    m.put("emailVerified", rs.getBoolean("email_verified"));
                    u.put(rs.getLong("id"), m);
                }, ids.toArray());
        Map<Long, String> attempts = lastAttempts(ids);
        for (Map<String, Object> r : rows) {
            long id = ((Number) r.get("id")).longValue();
            Map<String, Object> m = u.get(id);
            r.put("lockedUntil", m == null ? null : m.get("lockedUntil"));
            r.put("failedLoginCount", m == null ? 0 : m.get("failedLoginCount"));
            r.put("emailVerified", m != null && Boolean.TRUE.equals(m.get("emailVerified")));
            r.put("lastLoginAttemptAt", attempts.get(id));
            r.put("lastBookingAt", iso(r.get("last_booking")));
            r.put("bookingsCount", r.get("bookings") == null ? 0 : r.get("bookings"));
        }
    }

    /** Same fields on the customer detail's {@code user} object (one account, so a few small queries). */
    public void enrichCustomerUser(Map<String, Object> user) {
        if (user == null || !(user.get("id") instanceof Number n)) return;
        long id = n.longValue();
        jdbc.query("SELECT locked_until, failed_login_count, email_verified FROM users WHERE id = ?", rs -> {
            user.put("lockedUntil", iso(rs.getTimestamp("locked_until")));
            user.put("failedLoginCount", rs.getInt("failed_login_count"));
            user.put("emailVerified", rs.getBoolean("email_verified"));
        }, id);
        user.put("lastLoginAttemptAt", lastAttempts(List.of(id)).get(id));
        jdbc.query("SELECT COUNT(*) AS n, MAX(appointment_date) AS last FROM appointments "
                + "WHERE LOWER(client_email) = LOWER(?)", rs -> {
            user.put("bookingsCount", rs.getLong("n"));
            user.put("lastBookingAt", iso(rs.getDate("last")));
        }, String.valueOf(user.get("email")));
    }

    private Map<Long, String> lastAttempts(Collection<Long> ids) {
        Map<Long, String> out = new HashMap<>();
        jdbc.query("SELECT user_id, MAX(created_at) AS at FROM login_attempts WHERE user_id IN ("
                + placeholders(ids.size()) + ") GROUP BY user_id",
                rs -> {
                    out.put(rs.getLong("user_id"), iso(rs.getTimestamp("at")));
                }, ids.toArray());
        return out;
    }

    // ------------------------------------------------------------------ 5. staff: invite resend + week

    public Map<String, Object> resendStaffInvite(String actor, long staffId) {
        String pid;
        try {
            pid = String.valueOf(jdbc.queryForObject("SELECT public_id FROM staff WHERE id = ?", Object.class, staffId));
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "İşçi tapılmadı");
        }
        if (doneRecently("staff.invite.resend", pid, 10)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Dəvət artıq yaxınlarda göndərilib. 10 dəqiqədən sonra yenidən cəhd edin.");
        }
        Map<String, Object> r;
        try {
            r = staffInvites.inviteStaff(staffId);
        } catch (ResponseStatusException e) {
            if (e.getStatusCode() == HttpStatus.BAD_REQUEST) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bu işçinin e-poçt ünvanı yoxdur");
            }
            if (e.getStatusCode() == HttpStatus.CONFLICT) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu işçinin artıq hesabı var, dəvət lazım deyil");
            }
            throw e;
        }
        boolean sent = Boolean.TRUE.equals(r.get("sent"));
        audit(actor, "staff.invite.resend", "staff", pid, (sent ? "sent " : "queued-failed ") + r.get("email"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", sent);
        out.put("message", sent ? "Dəvət " + r.get("email") + " ünvanına göndərildi (7 gün etibarlıdır)"
                : "Dəvət yaradıldı, lakin e-poçt göndərilə bilmədi. Bir az sonra yenidən cəhd edin.");
        return out;
    }

    /** Next 7 Baku days: active bookings of the member and the hours they are scheduled to work (time off not netted out). */
    public Map<String, Object> staffWeek(long staffId) {
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ?", Integer.class, staffId);
        if (exists == null || exists == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "İşçi tapılmadı");
        LocalDate today = LocalDate.now(BAKU);
        LocalDate last = today.plusDays(6);
        Map<String, Double> hours = new HashMap<>();
        jdbc.query("SELECT day_of_week, start_time, end_time, is_working FROM staff_working_hours WHERE staff_id = ?",
                rs -> {
                    if (!rs.getBoolean("is_working")) return;
                    LocalTime s = rs.getTime("start_time").toLocalTime();
                    LocalTime e = rs.getTime("end_time").toLocalTime();
                    double h = e.isAfter(s) ? Duration.between(s, e).toMinutes() / 60.0 : 0;
                    hours.merge(rs.getString("day_of_week").toUpperCase(), h, Double::sum);
                }, staffId);
        Map<LocalDate, Long> counts = new HashMap<>();
        jdbc.query("SELECT appointment_date, COUNT(*) AS n FROM appointments WHERE staff_id = ? "
                + "AND appointment_date BETWEEN ? AND ? AND status IN ('PENDING', 'CONFIRMED', 'COMPLETED') "
                + "GROUP BY appointment_date",
                rs -> {
                    counts.put(rs.getDate("appointment_date").toLocalDate(), rs.getLong("n"));
                }, staffId, java.sql.Date.valueOf(today), java.sql.Date.valueOf(last));
        List<Map<String, Object>> days = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            LocalDate d = today.plusDays(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", d.toString());
            m.put("bookings", counts.getOrDefault(d, 0L));
            m.put("hoursOpen", Math.round(hours.getOrDefault(d.getDayOfWeek().name(), 0.0) * 10) / 10.0);
            days.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", days);
        return out;
    }

    // ------------------------------------------------------------------ 6. remind salon

    private static final Map<String, String> REMIND_BODY = Map.of(
            "SERVICES", "booqi profilində salonunuza hələ xidmət əlavə olunmayıb. Xidmət olmadan müştərilər rezerv edə bilmir. "
                    + "Salon panelində «Xidmətlər» bölməsinə ən azı bir xidmət əlavə etmək kifayətdir.",
            "HOURS", "booqi profilində salonunuzun iş saatları hələ təyin olunmayıb. İş saatları olmadan müştərilər boş vaxt görmür. "
                    + "Salon panelində «İş saatları» bölməsini doldurmağınızı xahiş edirik.",
            "TEAM", "booqi profilində salonunuzda rezerv qəbul edən işçi hələ yoxdur. Salon panelində «Komanda» bölməsində "
                    + "ən azı bir işçi əlavə edib iş saatlarını təyin etməyiniz kifayətdir.",
            "OTHER", "booqi profilinizdə tamamlanmalı olan bir neçə məlumat qalıb. Salon panelinə daxil olub profilinizə "
                    + "baxmağınızı xahiş edirik.");

    static String remindText(String reason, String salonName, String note) {
        String body = REMIND_BODY.get(reason);
        if (body == null) return null;
        StringBuilder sb = new StringBuilder("Salam,\n\n").append(salonName == null ? "Salonunuz" : salonName)
                .append(" üçün xatırlatma: ").append(body);
        String n = sanitizeNote(note);
        if (n != null) sb.append("\n\nQeyd: ").append(n);
        sb.append("\n\nSualınız olsa, bu məktuba cavab yaza bilərsiniz.\n\nHörmətlə,\nbooqi komandası");
        return sb.toString();
    }

    /** Plain-text mail: control characters and angle brackets / ampersands are removed, 300 characters at most. */
    static String sanitizeNote(String note) {
        if (note == null) return null;
        String n = note.replaceAll("[\\p{Cntrl}<>&]", " ").replaceAll("\\s+", " ").trim();
        if (n.isEmpty()) return null;
        return n.length() > 300 ? n.substring(0, 300) : n;
    }

    public Map<String, Object> remindSalon(String actor, long businessId, String reason, String note) {
        String r = reason == null ? "" : reason.trim().toUpperCase(java.util.Locale.ROOT);
        if (!REMIND_BODY.containsKey(r)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "reason SERVICES, HOURS, TEAM və ya OTHER olmalıdır");
        }
        Map<String, Object> biz;
        try {
            biz = jdbc.queryForMap("SELECT b.public_id, b.name, u.email AS owner_email FROM businesses b "
                    + "LEFT JOIN users u ON u.id = b.owner_id WHERE b.id = ?", businessId);
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon tapılmadı");
        }
        String pid = String.valueOf(biz.get("public_id"));
        String to = biz.get("owner_email") == null ? null : String.valueOf(biz.get("owner_email")).trim();
        if (to == null || to.isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Salonun sahibinin e-poçt ünvanı yoxdur");
        }
        if (doneRecently("salon.remind", pid, 24 * 60)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Bu salona xatırlatma son 24 saatda göndərilib. Sabah yenidən cəhd edin.");
        }
        String text = remindText(r, String.valueOf(biz.get("name")), note);
        boolean queued = messages.sendOpsAlert(to, "booqi: salon profilinizi tamamlayın", text);
        if (!queued) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "E-poçt göndərilə bilmədi, bir az sonra yenidən cəhd edin");
        }
        audit(actor, "salon.remind", "business", pid, r + (sanitizeNote(note) == null ? "" : " + note"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("message", "Xatırlatma salon sahibinə göndərildi");
        return out;
    }
}

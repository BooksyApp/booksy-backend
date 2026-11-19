package com.booksy.booking.service;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W1-01: the salon's manual WhatsApp reminder list — tomorrow's (or a given day's) bookings,
 * each with a ready wa.me link whose text is in the client's language (az/ru/en) and names the
 * salon, service, time and the manage/cancel link. Free: no WhatsApp API, the salon presses send.
 */
@Service
public class WhatsAppReminderService {

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter DMY = DateTimeFormatter.ofPattern("dd.MM.yyyy");

    private final JdbcTemplate jdbc;

    @Value("${app.site-url:https://getbooqi.tech}")
    private String siteUrl = "https://getbooqi.tech";

    public WhatsAppReminderService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> list(long businessId, LocalDate requested) {
        Map<String, Object> salon = jdbc.queryForMap("SELECT name, timezone FROM businesses WHERE id = ?", businessId);
        ZoneId zone = zoneOf((String) salon.get("timezone"));
        LocalDate tomorrow = LocalDate.now(zone).plusDays(1);
        LocalDate day = requested == null ? tomorrow : requested;
        String salonName = String.valueOf(salon.get("name"));

        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> a : jdbc.queryForList(
                "SELECT a.public_id, a.client_name, a.client_phone, a.service_name, a.start_time, a.preferred_locale,"
                        + " a.whatsapp_reminder_sent_at, st.name AS staff_name"
                        + " FROM appointments a LEFT JOIN staff st ON st.id = a.staff_id"
                        + " WHERE a.business_id = ? AND a.appointment_date = ?"
                        + " AND a.status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED')"
                        // FG-W3-01: one message per package visit (its lead segment).
                        + " AND (a.package_service_id IS NULL OR a.package_lead)"
                        + " ORDER BY a.start_time, a.client_name",
                businessId, day)) {
            String phone = e164Digits((String) a.get("client_phone"));
            String time = a.get("start_time") == null ? "" : String.valueOf(a.get("start_time")).substring(0, 5);
            String link = base() + "/activity/" + a.get("public_id");
            String text = text(locale((String) a.get("preferred_locale")), firstName((String) a.get("client_name")),
                    salonName, String.valueOf(a.get("service_name")), time, day.equals(tomorrow) ? null : day.format(DMY),
                    link);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(a.get("public_id")));
            r.put("clientName", a.get("client_name"));
            r.put("phone", phone == null ? null : "+" + phone);
            r.put("serviceName", a.get("service_name"));
            r.put("staffName", a.get("staff_name"));
            r.put("startTime", time);
            r.put("text", text);
            r.put("waUrl", phone == null ? null
                    : "https://wa.me/" + phone + "?text=" + URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20"));
            r.put("sentAt", a.get("whatsapp_reminder_sent_at") == null ? null : String.valueOf(a.get("whatsapp_reminder_sent_at")));
            rows.add(r);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", day.toString());
        out.put("rows", rows);
        return out;
    }

    /** Marks (or with sent=false, unmarks) the reminder of one of this salon's bookings. */
    public void markSent(long businessId, UUID appointmentPublicId, boolean sent) {
        int n = jdbc.update("UPDATE appointments SET whatsapp_reminder_sent_at = " + (sent ? "now()" : "NULL")
                + " WHERE public_id = ? AND business_id = ?", appointmentPublicId, businessId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
    }

    static String text(String lang, String name, String salon, String service, String time, String date, String link) {
        String hi = name == null || name.isBlank() ? "" : " " + name;
        return switch (lang) {
            case "ru" -> "Здравствуйте" + hi + "! Напоминаем: " + (date == null ? "завтра" : date) + " в " + time
                    + " — " + service + " в " + salon + ". Отменить или перенести: " + link;
            case "en" -> "Hi" + hi + "! A reminder: " + (date == null ? "tomorrow" : date) + " at " + time + " — "
                    + service + " at " + salon + ". To cancel or reschedule: " + link;
            default -> "Salam" + hi + "! Xatırlatma: " + (date == null ? "sabah" : date) + " saat " + time + " — "
                    + salon + ", " + service + ". Ləğv etmək və ya dəyişmək üçün: " + link;
        };
    }

    static String locale(String raw) {
        if (raw == null) return "az";
        String l = raw.trim().toLowerCase();
        return l.startsWith("ru") ? "ru" : l.startsWith("en") ? "en" : "az";
    }

    /**
     * wa.me wants the international number as digits only. Azerbaijani local forms (0501234567,
     * 501234567) get 994; anything already international keeps its country code. Null = no usable phone.
     */
    static String e164Digits(String raw) {
        if (raw == null) return null;
        String d = raw.replaceAll("[^0-9]", "");
        if (raw.trim().startsWith("00")) d = d.substring(2);
        if (d.length() == 10 && d.startsWith("0")) d = "994" + d.substring(1);
        else if (d.length() == 9 && !d.startsWith("0")) d = "994" + d;
        return d.length() >= 10 && d.length() <= 15 ? d : null;
    }

    private static String firstName(String full) {
        return full == null ? null : full.trim().split("\\s+")[0];
    }

    private static ZoneId zoneOf(String tz) {
        try {
            return tz == null || tz.isBlank() ? ZoneId.of("Asia/Baku") : ZoneId.of(tz);
        } catch (Exception e) {
            return ZoneId.of("Asia/Baku");
        }
    }

    private String base() {
        return siteUrl == null ? "" : siteUrl.replaceAll("/+$", "");
    }
}

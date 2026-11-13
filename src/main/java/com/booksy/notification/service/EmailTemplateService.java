package com.booksy.notification.service;

import java.util.Locale;

import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.util.LocaleSupport;

/**
 * #306: renders every client-facing template through {@link MessageSource}
 * (backed by {@code messages.properties} / {@code messages_es.properties}) instead of
 * hardcoded English text, so a new locale is a translation file, not a code change.
 */
@Service
@RequiredArgsConstructor
public class EmailTemplateService {

    private final MessageSource messageSource;

    // Setter-injected so the tests that build this by hand need not supply it.
    private com.booksy.business.api.SalonSlugs salonSlugs;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSalonSlugs(com.booksy.business.api.SalonSlugs salonSlugs) {
        this.salonSlugs = salonSlugs;
    }

    // #246: no hardcoded "$". Amounts render as "12.00 USD"; the code is configurable
    // (a per-business currency would need a notification->business API and is a follow-up).
    @org.springframework.beans.factory.annotation.Value("${notification.currency-code:USD}")
    private String currencyCode = "USD";

    @org.springframework.beans.factory.annotation.Value("${app.site-url:https://srv1946733.hstgr.cloud}")
    private String siteUrl = "https://srv1946733.hstgr.cloud";

    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setJdbc(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The booking's salon: its id (for links) and currency. Null when it cannot be read. */
    private java.util.Map<String, Object> salonOf(BookingNotificationEvent e) {
        if (jdbc == null || e.bookingId() == null) return null;
        try {
            java.util.List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT a.public_id, b.id AS business_id, b.currency, b.name AS business_name, st.name AS staff_name "
                    + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                    + "LEFT JOIN staff st ON st.id = a.staff_id WHERE a.id = ?", e.bookingId());
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception ex) {
            return null;
        }
    }

    private String money(BookingNotificationEvent e) {
        java.math.BigDecimal amount = e.price() != null ? e.price() : java.math.BigDecimal.ZERO;
        // The salon's own currency: this printed "50.00 USD" for every salon, Kraków or Baku.
        java.util.Map<String, Object> salon = salonOf(e);
        Object own = salon == null ? null : salon.get("currency");
        String code = own != null && !String.valueOf(own).isBlank() ? String.valueOf(own)
                : currencyCode != null && !currencyCode.isBlank() ? currencyCode : "USD";
        return "%.2f %s".formatted(amount, code);
    }

    /** The event's name when it carries one, else the booking's own ("TBD" / "us" read badly). */
    private String staffOf(BookingNotificationEvent e, Locale l) {
        if (e.staffName() != null && !e.staffName().isBlank()) return e.staffName();
        java.util.Map<String, Object> salon = salonOf(e);
        Object n = salon == null ? null : salon.get("staff_name");
        return n != null ? String.valueOf(n) : tbd(l);
    }

    private String salonNameOf(BookingNotificationEvent e, Locale l) {
        if (e.businessName() != null && !e.businessName().isBlank()) return e.businessName();
        java.util.Map<String, Object> salon = salonOf(e);
        Object n = salon == null ? null : salon.get("business_name");
        return n != null ? String.valueOf(n) : us(l);
    }

    private String base() {
        return siteUrl == null ? "" : siteUrl.replaceAll("/+$", "");
    }

    /** A link to the booking on the site; the email shows it as a button. */
    private String withBookingLink(String body, BookingNotificationEvent e) {
        if (e.bookingId() == null) return body;
        // The link carries the booking's public UUID, never the sequential id.
        java.util.Map<String, Object> salon = salonOf(e);
        Object publicId = salon == null ? null : salon.get("public_id");
        if (publicId == null) return body;
        return body + "\n\n" + msg(locale(e), "booking.link.view") + "\n" + base() + "/activity/" + publicId;
    }

    /** After a cancellation: back to the salon to book again. */
    private String withRebookLink(String body, BookingNotificationEvent e) {
        java.util.Map<String, Object> salon = salonOf(e);
        if (salon == null || salon.get("business_id") == null) return body;
        return body + "\n\n" + msg(locale(e), "booking.link.rebook") + "\n" + base() + "/salon/" + salonRef(salon.get("business_id"));
    }

    private Locale locale(BookingNotificationEvent e) {
        return Locale.forLanguageTag(LocaleSupport.normalize(e.locale()));
    }

    private String msg(Locale locale, String key, Object... args) {
        return messageSource.getMessage(key, args, locale);
    }

    private String tbd(Locale locale) {
        return msg(locale, "common.tbd");
    }

    private String us(Locale locale) {
        return msg(locale, "common.us");
    }

    public String bookingConfirmedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.confirmed.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingConfirmedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return withBookingLink(msg(l, "booking.confirmed.body",
                e.clientName(),
                e.serviceName(),
                staffOf(e, l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                salonNameOf(e, l)), e);
    }

    // #241: pre-appointment reminder — the highest-ROI notification this domain lacks
    // (measurably cuts no-shows), and previously didn't exist in any form.
    public String bookingReminderSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.reminder.subject", e.serviceName(), e.startTime());
    }

    /** salon-hub: asking a customer who has been and paid to say how it went. */
    public String reviewRequestSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "review.request.subject", e.serviceName(), e.businessName());
    }

    public String reviewRequestBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "review.request.body",
                e.clientName(), e.businessName(), e.serviceName(), e.appointmentDate());
    }

    public String paymentFailedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "payment.failed.subject", e.businessName());
    }

    public String paymentFailedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "payment.failed.body",
                e.clientName(),
                e.serviceName(),
                e.businessName(),
                e.appointmentDate(),
                e.startTime());
    }

    public String bookingReminderBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return withBookingLink(msg(l, "booking.reminder.body",
                e.clientName(),
                e.serviceName(),
                staffOf(e, l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                salonNameOf(e, l)), e);
    }

    public String bookingCancelledSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.cancelled.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingCancelledBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return withRebookLink(msg(l, "booking.cancelled.body",
                e.clientName(),
                e.serviceName(),
                e.appointmentDate(),
                e.startTime(),
                e.endTime()), e);
    }

    public String bookingUpdatedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.updated.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingUpdatedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return withBookingLink(msg(l, "booking.updated.body",
                e.clientName(),
                e.serviceName(),
                staffOf(e, l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                salonNameOf(e, l)), e);
    }

    public String bookingRescheduledSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.rescheduled.subject", e.serviceName(), e.appointmentDate());
    }

    public String bookingRescheduledBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return withBookingLink(msg(l, "booking.rescheduled.body",
                e.clientName(),
                e.serviceName(),
                staffOf(e, l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                money(e),
                salonNameOf(e, l)), e);
    }

    /** The salon's public slug for links; the id only if the slug cannot be read. */
    private String salonRef(Object businessId) {
        if (salonSlugs == null || !(businessId instanceof Number n)) return String.valueOf(businessId);
        return salonSlugs.slugFor(n.longValue()).orElse(String.valueOf(businessId));
    }
}

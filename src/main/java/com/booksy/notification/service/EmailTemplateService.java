package com.booksy.notification.service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import lombok.RequiredArgsConstructor;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.notification.email.CalendarEvent;
import com.booksy.notification.email.EmailHtml;
import com.booksy.notification.email.EmailHtml.Item;
import com.booksy.notification.email.EmailHtml.Link;
import com.booksy.notification.email.EmailHtml.Row;
import com.booksy.notification.email.EmailLocale;

/**
 * #306: renders every client-facing template through {@link MessageSource}
 * (messages.properties + _az, _ru, _es) instead of hardcoded English text, so a new
 * locale is a translation file, not a code change.
 *
 * Two outputs per email: the plain text (also the SMS and push text, unchanged in shape)
 * and the branded HTML built from {@link EmailHtml}'s pieces. The language is the
 * recipient's saved one, else the booking's, else the salon country's default, else English
 * ({@link EmailLocale#resolve}).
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

    // FG-W3-11: the salon's own paragraph per booking email kind and language; optional, like salonSlugs.
    private com.booksy.business.api.BusinessNotificationTextsApi notificationTexts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setNotificationTexts(com.booksy.business.api.BusinessNotificationTextsApi notificationTexts) {
        this.notificationTexts = notificationTexts;
    }

    // #246: no hardcoded "$". Amounts render as "12.00 USD"; the salon's own currency wins.
    @org.springframework.beans.factory.annotation.Value("${notification.currency-code:USD}")
    private String currencyCode = "USD";

    @org.springframework.beans.factory.annotation.Value("${app.site-url:https://srv1946733.hstgr.cloud}")
    private String siteUrl = "https://srv1946733.hstgr.cloud";

    /** The salon panel's origin (HUB_URL), e.g. https://business.getbooqi.tech. */
    @org.springframework.beans.factory.annotation.Value("${app.hub-url:https://business.getbooqi.tech}")
    private String hubUrl = "https://business.getbooqi.tech";

    /** Where people can write to us; shown in every footer. */
    @org.springframework.beans.factory.annotation.Value("${notification.email.support-address:support@getbooqi.tech}")
    private String supportEmail = "support@getbooqi.tech";

    /** The company's legal name and address for the footer; a placeholder until it is registered. */
    @org.springframework.beans.factory.annotation.Value("${notification.email.legal-address:booqi · [legal address]}")
    private String legalAddress = "booqi · [legal address]";

    /** Where "/api/public/uploads/.." photos are served from; the site's own origin in production. */
    @org.springframework.beans.factory.annotation.Value("${app.api-public-url:${app.site-url:https://srv1946733.hstgr.cloud}}")
    private String apiPublicUrl = "https://srv1946733.hstgr.cloud";

    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** A salon photo as an absolute URL an email client can load; null when there is none. */
    private String absolute(String url) {
        if (url == null || url.isBlank()) return null;
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        String b = apiPublicUrl == null ? base() : apiPublicUrl.replaceAll("/+$", "");
        return b + (url.startsWith("/") ? url : "/" + url);
    }

    /** Cover photo and colour of a salon, for emails that do not start from a booking. */
    private String[] coverOf(Long businessId) {
        if (jdbc == null || businessId == null) return new String[] {null, null};
        try {
            List<Map<String, Object>> r = jdbc.queryForList("SELECT cover_image_url, "
                    + "COALESCE(brand_color, primary_color) AS color FROM businesses WHERE id = ?", businessId);
            return r.isEmpty() ? new String[] {null, null}
                    : new String[] {absolute(str(r.get(0).get("cover_image_url"))), str(r.get(0).get("color"))};
        } catch (Exception ex) {
            return new String[] {null, null};
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setJdbc(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One email ready to log and send. {@code ics} is null unless the email carries a calendar file. */
    public record Rendered(String subject, String text, String html, String ics) {}

    // ───────────────────────────── booking facts ─────────────────────────────

    /** What the email needs about a booking beyond the event: read once, then reused for a few seconds. */
    record Facts(String publicId, Long businessId, String currency, String businessName, String staffName,
                 String address, Number lat, Number lng, String timezone, String brandColor,
                 String countryLocale, String bookingLocale, String userLocale, Object visitId,
                 String clientAnswers, String paymentPreference, String coverUrl,
                 String priceType, BigDecimal priceMax) {}

    /** priceType / priceMax: FROM or RANGE while the visit is unpaid (price is then the minimum). */
    record VisitItem(String service, LocalTime start, LocalTime end, BigDecimal price, String staff, String status,
                     String priceType, BigDecimal priceMax) {}

    private record Cached(Facts facts, long at) {}

    private final Map<Long, Cached> factsCache = new ConcurrentHashMap<>();

    private Facts facts(Long bookingId) {
        if (jdbc == null || bookingId == null) return null;
        long now = System.currentTimeMillis();
        Cached c = factsCache.get(bookingId);
        if (c != null && now - c.at() < 5_000) return c.facts();
        if (factsCache.size() > 500) factsCache.clear();
        Facts f = null;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT a.public_id, a.visit_id, a.client_answers, a.preferred_locale, a.payment_preference, "
                    + "b.id AS business_id, b.currency, b.name AS business_name, b.address, b.latitude, b.longitude, "
                    + "b.timezone, b.cover_image_url, COALESCE(b.brand_color, b.primary_color) AS brand_color, "
                    + "sc.default_locale AS country_locale, st.name AS staff_name, "
                    + "(SELECT u.preferred_locale FROM users u WHERE LOWER(u.email) = LOWER(a.client_email) "
                    + " AND u.preferred_locale IS NOT NULL LIMIT 1) AS user_locale, "
                    + PRICE_TYPE_COLS
                    + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                    + "LEFT JOIN staff st ON st.id = a.staff_id "
                    + "LEFT JOIN supported_countries sc ON sc.code = b.country_code WHERE a.id = ?", bookingId);
            if (!rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                f = new Facts(str(r.get("public_id")), r.get("business_id") instanceof Number n ? n.longValue() : null,
                        str(r.get("currency")), str(r.get("business_name")), str(r.get("staff_name")),
                        str(r.get("address")), (Number) r.get("latitude"), (Number) r.get("longitude"),
                        str(r.get("timezone")), str(r.get("brand_color")), str(r.get("country_locale")),
                        str(r.get("preferred_locale")), str(r.get("user_locale")), r.get("visit_id"),
                        str(r.get("client_answers")), str(r.get("payment_preference")),
                        str(r.get("cover_image_url")), str(r.get("price_type")), decimal(r.get("price_max")));
            }
        } catch (Exception ex) {
            f = null;
        }
        factsCache.put(bookingId, new Cached(f, now));
        return f;
    }

    private List<VisitItem> visit(Facts f) {
        if (jdbc == null || f == null || f.visitId() == null) return List.of();
        try {
            List<VisitItem> out = new ArrayList<>();
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT a.service_name, a.start_time, a.end_time, a.price, a.status, st.name AS staff_name, "
                    + PRICE_TYPE_COLS
                    + "FROM appointments a LEFT JOIN staff st ON st.id = a.staff_id "
                    + "WHERE a.visit_id = ? ORDER BY a.start_time, a.id", f.visitId())) {
                out.add(new VisitItem(str(r.get("service_name")), toTime(r.get("start_time")), toTime(r.get("end_time")),
                        r.get("price") instanceof BigDecimal b ? b : r.get("price") instanceof Number n
                                ? new BigDecimal(n.toString()) : null,
                        str(r.get("staff_name")), str(r.get("status")),
                        str(r.get("price_type")), decimal(r.get("price_max"))));
            }
            return out;
        } catch (Exception ex) {
            return List.of();
        }
    }

    /** The service's price type and RANGE upper end; an already-paid visit's price is final (FIXED). */
    private static final String PRICE_TYPE_COLS =
            "(CASE WHEN a.payment_status = 'PAID' THEN 'FIXED' ELSE (SELECT sv.price_type FROM services sv "
            + " WHERE sv.id = a.service_id) END) AS price_type, "
            + "(CASE WHEN a.payment_status = 'PAID' THEN NULL ELSE (SELECT CASE WHEN sv.price_type = 'RANGE' "
            + " THEN sv.price_max END FROM services sv WHERE sv.id = a.service_id) END) AS price_max ";

    private static BigDecimal decimal(Object o) {
        return o instanceof BigDecimal b ? b : o instanceof Number n ? new BigDecimal(n.toString()) : null;
    }

    /**
     * One service's price as the customer should read it: "30 ₼", "ən azı 30 ₼" (FROM), "30–50 ₼"
     * (RANGE), "Pulsuz" (FIXED 0). The stored FROM / RANGE price is a minimum, never an exact figure.
     */
    String priceText(BigDecimal price, String priceType, BigDecimal priceMax, String currency, String lang) {
        if (price == null) return "";
        if ("RANGE".equalsIgnoreCase(priceType) && priceMax != null && priceMax.compareTo(price) > 0) {
            return EmailLocale.money(price, null, lang) + "–" + EmailLocale.money(priceMax, currency, lang);
        }
        if ("FROM".equalsIgnoreCase(priceType) || "RANGE".equalsIgnoreCase(priceType)) {
            return m(lang, "email.price.from", EmailLocale.money(price, currency, lang));
        }
        if (price.signum() == 0) return m(lang, "email.price.free");
        return EmailLocale.money(price, currency, lang);
    }

    private static LocalTime toTime(Object o) {
        if (o instanceof java.sql.Time t) return t.toLocalTime();
        if (o instanceof LocalTime t) return t;
        return o == null ? null : EmailLocale.parseTime(o.toString());
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private String money(BookingNotificationEvent e) {
        BigDecimal amount = e.price() != null ? e.price() : BigDecimal.ZERO;
        // The salon's own currency: this printed "50.00 USD" for every salon, Kraków or Baku.
        Facts f = facts(e.bookingId());
        String exact = "%.2f %s".formatted(amount, currencyOf(f));
        if (f == null || !isVariable(f.priceType())) return exact;
        // A FROM / RANGE price is the minimum, not what the visit will cost.
        String lang = locale(e).getLanguage();
        if ("RANGE".equalsIgnoreCase(f.priceType()) && f.priceMax() != null && f.priceMax().compareTo(amount) > 0) {
            return "%.2f–%.2f %s".formatted(amount, f.priceMax(), currencyOf(f));
        }
        return m(lang, "email.price.from", exact);
    }

    private static boolean isVariable(String priceType) {
        return "FROM".equalsIgnoreCase(priceType) || "RANGE".equalsIgnoreCase(priceType);
    }

    private String currencyOf(Facts f) {
        if (f != null && f.currency() != null && !f.currency().isBlank()) return f.currency();
        return currencyCode != null && !currencyCode.isBlank() ? currencyCode : "USD";
    }

    /** The event's name when it carries one, else the booking's own ("TBD" / "us" read badly). */
    private String staffOf(BookingNotificationEvent e, Locale l) {
        Facts f = facts(e.bookingId());
        // m-17: a visit with several masters names each one, not just the first.
        List<String> masters = visit(f).stream()
                .filter(v -> !"CANCELLED".equalsIgnoreCase(v.status()))
                .map(VisitItem::staff).filter(n -> n != null && !n.isBlank()).distinct().toList();
        if (masters.size() > 1) return String.join(" · ", masters);
        if (e.staffName() != null && !e.staffName().isBlank()) return e.staffName();
        return f != null && f.staffName() != null ? f.staffName() : tbd(l);
    }

    private String salonNameOf(BookingNotificationEvent e, Locale l) {
        if (e.businessName() != null && !e.businessName().isBlank()) return e.businessName();
        Facts f = facts(e.bookingId());
        return f != null && f.businessName() != null ? f.businessName() : us(l);
    }

    /**
     * A page of the salon's panel: {@code <hub>/<slug>_<publicId>/<page>}. The numeric id never
     * goes into a URL; when the key cannot be read the link opens the panel's front door.
     */
    private String panelUrl(Long businessId, String page) {
        String hub = hubUrl == null ? "" : hubUrl.replaceAll("/+$", "");
        if (businessId == null || salonSlugs == null) return hub + "/";
        return salonSlugs.panelKeyFor(businessId).map(k -> hub + "/" + k + page).orElse(hub + "/");
    }

    private String base() {
        return siteUrl == null ? "" : siteUrl.replaceAll("/+$", "");
    }

    private String bookingUrl(Facts f) {
        return f == null || f.publicId() == null ? null : base() + "/activity/" + f.publicId();
    }

    private String salonUrl(Long businessId) {
        return businessId == null ? null : base() + "/salon/" + salonRef(businessId);
    }

    /**
     * R02 L-7: "Book again" with the same salon, service and team member already picked
     * (booqi-web /salon/{ref}/book?serviceId=&staffId=). A client who first came through the
     * salon's own link or QR code goes back the same way (?src=link): the salon's page then
     * shows no other salons, and the booking still counts as the salon's own.
     */
    String rebookUrl(Long bookingId) {
        if (jdbc == null || bookingId == null) return null;
        try {
            // UUID phase 2: the link carries the service's and staff member's PUBLIC ids.
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT a.business_id, sv.public_id AS service_ref, st.public_id AS staff_ref, a.booking_source "
                            + "FROM appointments a LEFT JOIN services sv ON sv.id = a.service_id "
                            + "LEFT JOIN staff st ON st.id = a.staff_id WHERE a.id = ?", bookingId);
            if (rows.isEmpty() || !(rows.get(0).get("business_id") instanceof Number b)) return null;
            Map<String, Object> r = rows.get(0);
            StringBuilder q = new StringBuilder();
            if (r.get("service_ref") != null) q.append("&serviceId=").append(r.get("service_ref"));
            if (r.get("service_ref") != null && r.get("staff_ref") != null) {
                q.append("&staffId=").append(r.get("staff_ref"));
            }
            Object src = r.get("booking_source");
            if ("web_link".equals(src) || "qr".equals(src)) q.append("&src=link");
            return salonUrl(b.longValue()) + "/book" + (q.length() == 0 ? "" : "?" + q.substring(1));
        } catch (Exception ex) {
            return null;
        }
    }

    /** A link to the booking on the site; the email shows it as a button. */
    private String withBookingLink(String body, BookingNotificationEvent e) {
        // The link carries the booking's public UUID, never the sequential id.
        String url = bookingUrl(facts(e.bookingId()));
        if (url == null) return body;
        return body + "\n\n" + msg(locale(e), "booking.link.view") + "\n" + url;
    }

    /** After a cancellation: back to the salon to book again. */
    private String withRebookLink(String body, BookingNotificationEvent e) {
        Facts f = facts(e.bookingId());
        if (f == null || f.businessId() == null) return body;
        return body + "\n\n" + msg(locale(e), "booking.link.rebook") + "\n" + salonUrl(f.businessId());
    }

    private String lang(BookingNotificationEvent e) {
        Facts f = facts(e.bookingId());
        return f == null ? EmailLocale.resolve(null, e.locale(), null)
                : EmailLocale.resolve(f.userLocale(), e.locale() != null ? e.locale() : f.bookingLocale(), f.countryLocale());
    }

    /** FG-W3-11: the salon's paragraph for this booking email kind, or null when none is set. */
    private String customParagraph(BookingNotificationEvent e, String kind) {
        if (notificationTexts == null || kind == null) return null;
        Facts f = facts(e.bookingId());
        if (f == null || f.businessId() == null) return null;
        String text = notificationTexts.customText(f.businessId(), kind, locale(e).getLanguage());
        return text == null || text.isBlank() ? null : text;
    }

    private static String customKind(String type) {
        return switch (type) {
            case "BOOKING_CONFIRMED" -> "CONFIRMATION";
            case "BOOKING_REMINDER" -> "REMINDER";
            case "BOOKING_CANCELLED", "BOOKING_DECLINED" -> "CANCELLATION";
            default -> null;
        };
    }

    private Locale locale(BookingNotificationEvent e) {
        return Locale.forLanguageTag(lang(e));
    }

    private String msg(Locale locale, String key, Object... args) {
        return resolve(key, args, locale);
    }

    // Operator-edited wording (admin > Notification templates); optional so hand-built tests need not supply it.
    private MessageOverrides overrides;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOverrides(MessageOverrides overrides) {
        this.overrides = overrides;
    }

    /** The operator's text when one exists for this key and language, else the bundled message. */
    private String resolve(String key, Object[] args, Locale locale) {
        if (overrides != null) {
            String custom = overrides.text(key, locale.getLanguage());
            if (custom != null) {
                try {
                    return MessageOverrides.format(custom, locale, args);
                } catch (Exception ex) {
                    // a broken override must not stop the email: fall through to the code's text
                }
            }
        }
        return messageSource.getMessage(key, args, locale);
    }

    private String tbd(Locale locale) {
        return msg(locale, "common.tbd");
    }

    private String us(Locale locale) {
        return msg(locale, "common.us");
    }

    /** "17 noyabr" for subject lines; the raw value when it is not a date. */
    private String subjectDate(String isoDate, Locale l) {
        LocalDate d = EmailLocale.parseDate(isoDate);
        return d == null ? String.valueOf(isoDate) : EmailLocale.shortDate(d, l.getLanguage());
    }

    // ───────────────────────────── subjects and plain text ─────────────────────────────

    public String bookingConfirmedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.confirmed.subject", e.serviceName(), subjectDate(e.appointmentDate(), l));
    }

    public String bookingConfirmedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        String body = msg(l, "booking.confirmed.body",
                e.clientName(),
                e.serviceName(),
                staffOf(e, l),
                subjectDate(e.appointmentDate(), l),
                e.startTime(),
                e.endTime(),
                money(e),
                salonNameOf(e, l));
        String custom = customParagraph(e, "CONFIRMATION");
        if (custom != null) body += "\n\n" + custom;
        // FG-W4-02: the service has a consent form to fill in before the visit.
        if (e.consentFormUrl() != null && !e.consentFormUrl().isBlank()) {
            body += "\n\n" + msg(l, "booking.confirmed.form") + "\n" + e.consentFormUrl();
        }
        // What the salon wants said about this service (prepare for it, what to bring...).
        if (e.serviceMessage() != null && !e.serviceMessage().isBlank()) {
            body += "\n\n" + msg(l, "booking.salon.message", salonNameOf(e, l)) + "\n" + e.serviceMessage().trim();
        }
        return withBookingLink(body, e);
    }

    // #241: pre-appointment reminder — the highest-ROI notification this domain lacks.
    public String bookingReminderSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.reminder.subject", e.serviceName(),
                subjectDate(e.appointmentDate(), l) + ", " + e.startTime());
    }

    /** salon-hub: asking a customer who has been and paid to say how it went. */
    public String reviewRequestSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "review.request.subject", e.serviceName(), salonNameOf(e, l));
    }

    public String reviewRequestBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        String body = msg(l, "review.request.body",
                e.clientName(), salonNameOf(e, l), e.serviceName(), e.appointmentDate());
        String again = rebookUrl(e.bookingId());
        return again == null ? body : body + "\n\n" + msg(l, "email.button.rebook") + ":\n" + again;
    }

    public String paymentFailedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "payment.failed.subject", salonNameOf(e, l));
    }

    public String paymentFailedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "payment.failed.body",
                e.clientName(),
                e.serviceName(),
                salonNameOf(e, l),
                e.appointmentDate(),
                e.startTime());
    }

    public String bookingReminderBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        String body = msg(l, "booking.reminder.body",
                e.clientName(),
                e.serviceName(),
                staffOf(e, l),
                e.appointmentDate(),
                e.startTime(),
                e.endTime(),
                salonNameOf(e, l));
        String custom = customParagraph(e, "REMINDER");
        if (custom != null) body += "\n\n" + custom;
        return withBookingLink(body, e);
    }

    /** Manual confirmation: the request reached the salon, nothing is confirmed yet. */
    public String bookingPendingSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.pending.subject", e.serviceName(), subjectDate(e.appointmentDate(), l));
    }

    public String bookingPendingBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.pending.body", e.clientName(), e.serviceName(), e.appointmentDate(), e.startTime(), e.endTime());
    }

    /** The salon turned a pending request down; its reason, when given, rides in serviceMessage. */
    public String bookingDeclinedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.declined.subject", e.serviceName(), subjectDate(e.appointmentDate(), l));
    }

    public String bookingDeclinedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        String body = msg(l, "booking.declined.body", e.clientName(), e.serviceName(), e.appointmentDate(), e.startTime(), e.endTime());
        if (e.serviceMessage() != null && !e.serviceMessage().isBlank()) {
            body += "\n\n" + msg(l, "booking.cancelled.salonNote", salonNameOf(e, l)) + "\n" + e.serviceMessage().trim();
        }
        return withRebookLink(body, e);
    }

    public String bookingCancelledSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.cancelled.subject", e.serviceName(), subjectDate(e.appointmentDate(), l));
    }

    public String bookingCancelledBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        String body = msg(l, "booking.cancelled.body",
                e.clientName(),
                e.serviceName(),
                e.appointmentDate(),
                e.startTime(),
                e.endTime());
        String custom = customParagraph(e, "CANCELLATION");
        if (custom != null) body += "\n\n" + custom;
        // When the salon cancelled and said why, the customer reads it here.
        if (e.serviceMessage() != null && !e.serviceMessage().isBlank()) {
            body += "\n\n" + msg(l, "booking.cancelled.salonNote", salonNameOf(e, l)) + "\n" + e.serviceMessage().trim();
        }
        return withRebookLink(body, e);
    }

    /** One service of a multi-service visit was cancelled by the salon; the rest stands. */
    public String visitChangedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.visitChanged.subject", salonNameOf(e, l), subjectDate(e.appointmentDate(), l));
    }

    public String visitChangedBody(BookingNotificationEvent e) {
        Locale l = locale(e);
        String body = msg(l, "booking.visitChanged.body",
                e.clientName(),
                salonNameOf(e, l),
                e.cancelledService(),
                e.remainingServices(),
                e.appointmentDate(),
                e.remainingStart(),
                e.remainingEnd(),
                e.remainingTotal() == null ? msg(l, "common.tbd") : e.remainingTotal().toPlainString());
        if (e.serviceMessage() != null && !e.serviceMessage().isBlank()) {
            body += "\n\n" + msg(l, "booking.cancelled.salonNote", salonNameOf(e, l)) + "\n" + e.serviceMessage().trim();
        }
        return withBookingLink(body, e);
    }

    public String bookingUpdatedSubject(BookingNotificationEvent e) {
        Locale l = locale(e);
        return msg(l, "booking.updated.subject", e.serviceName(), subjectDate(e.appointmentDate(), l));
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
        return msg(l, "booking.rescheduled.subject", e.serviceName(), subjectDate(e.appointmentDate(), l));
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
    /** The salon's slug, else its public UUID — never the internal number (UUID phase 2). */
    private String salonRef(Object businessId) {
        if (!(businessId instanceof Number n)) return String.valueOf(businessId);
        if (salonSlugs != null) {
            java.util.Optional<String> slug = salonSlugs.slugFor(n.longValue());
            if (slug.isPresent()) return slug.get();
        }
        if (jdbc != null) {
            try {
                Object pid = jdbc.queryForObject("SELECT public_id FROM businesses WHERE id = ?", Object.class, n.longValue());
                if (pid != null) return pid.toString();
            } catch (Exception ignored) {
                // fall through
            }
        }
        return "";
    }

    // ───────────────────────────── HTML: booking emails ─────────────────────────────

    private String logoUrl() {
        String b = base();
        return b.isEmpty() ? null : b + "/brand/email-logo.png";
    }

    private String m(String lang, String key, Object... args) {
        return resolve(key, args, Locale.forLanguageTag(lang));
    }

    private static String firstName(String full) {
        if (full == null || full.isBlank()) return null;
        return full.trim().split("\\s+")[0];
    }

    /** "Görüşənədək, Aysel!" when there is a name; the key's ".anon" form when there is not. */
    private String named(String lang, String key, String first, Object... rest) {
        if (first == null) return m(lang, key + ".anon", rest);
        Object[] args = new Object[rest.length + 1];
        args[0] = first;
        System.arraycopy(rest, 0, args, 1, rest.length);
        return m(lang, key, args);
    }

    private EmailHtml.Footer footer(String lang, String reasonKey, Object reasonArg, boolean formal,
                                    String unsubscribeUrl) {
        return new EmailHtml.Footer(
                mf(lang, formal, reasonKey, reasonArg),
                mf(lang, formal, "email.footer.contact"),
                supportEmail,
                m(lang, "email.footer.unsubscribe"),
                unsubscribeUrl,
                m(lang, "email.footer.tagline"),
                legalAddress);
    }

    private String directionsUrl(Facts f) {
        if (f == null) return null;
        if (f.lat() != null && f.lng() != null) {
            return "https://www.google.com/maps/dir/?api=1&destination=" + f.lat() + "," + f.lng();
        }
        if (f.address() != null && !f.address().isBlank()) {
            return "https://www.google.com/maps/search/?api=1&query="
                    + java.net.URLEncoder.encode(f.address(), java.nio.charset.StandardCharsets.UTF_8);
        }
        return null;
    }

    private List<Row> answers(Facts f) {
        if (f == null || f.clientAnswers() == null || f.clientAnswers().isBlank()) return List.of();
        try {
            com.fasterxml.jackson.databind.JsonNode arr = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(f.clientAnswers());
            List<Row> out = new ArrayList<>();
            if (arr != null && arr.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode n : arr) {
                    String q = n.path("question").asText("");
                    String a = n.path("answer").asText("");
                    if (!q.isBlank() && !a.isBlank()) out.add(new Row(q, a));
                }
            }
            return out;
        } catch (Exception ex) {
            return List.of();
        }
    }

    /** The summary card for a booking: the visit's services when it has several, else the one. */
    private EmailHtml.Summary summary(BookingNotificationEvent e, Facts f, String lang, boolean allStruck,
                                      boolean payAtSalon) {
        String currency = currencyOf(f);
        LocalDate date = EmailLocale.parseDate(e.appointmentDate());
        List<VisitItem> rows = visit(f);
        List<Item> items = new ArrayList<>();
        LocalTime from = null;
        LocalTime to = null;
        BigDecimal total = BigDecimal.ZERO;
        // FROM / RANGE: the total is an estimate. totalMax is the upper end while every variable
        // item is a RANGE; one FROM item leaves it open ("from X").
        BigDecimal totalMax = BigDecimal.ZERO;
        boolean variable = false;
        boolean totalKnown = true;
        // A whole cancelled booking is simply crossed out; the note is for one service of several.
        String struck = allStruck ? null : m(lang, "email.summary.cancelled");
        if (rows.size() > 1) {
            // A visit: each service shows its own state; "all crossed out" only when all are cancelled.
            allStruck = rows.stream().allMatch(v -> "CANCELLED".equalsIgnoreCase(v.status()));
            struck = allStruck ? null : m(lang, "email.summary.cancelled");
            for (VisitItem v : rows) {
                boolean cancelled = "CANCELLED".equalsIgnoreCase(v.status());
                long mins = v.start() != null && v.end() != null ? Duration.between(v.start(), v.end()).toMinutes() : 0;
                items.add(new Item(v.service(), meta(v.staff(), mins, lang),
                        priceText(v.price(), v.priceType(), v.priceMax(), currency, lang), cancelled, struck));
                if (!cancelled || allStruck) {
                    if (v.start() != null && (from == null || v.start().isBefore(from))) from = v.start();
                    if (v.end() != null && (to == null || v.end().isAfter(to))) to = v.end();
                    if (v.price() == null) totalKnown = false;
                    else {
                        total = total.add(v.price());
                        if ("RANGE".equalsIgnoreCase(v.priceType()) && v.priceMax() != null) {
                            totalMax = totalMax == null ? null : totalMax.add(v.priceMax());
                            variable = true;
                        } else if ("FROM".equalsIgnoreCase(v.priceType()) || "RANGE".equalsIgnoreCase(v.priceType())) {
                            totalMax = null;
                            variable = true;
                        } else if (totalMax != null) {
                            totalMax = totalMax.add(v.price());
                        }
                    }
                }
            }
        } else {
            from = EmailLocale.parseTime(e.startTime());
            to = EmailLocale.parseTime(e.endTime());
            long mins = from != null && to != null ? Duration.between(from, to).toMinutes() : 0;
            String staff = e.staffName() != null && !e.staffName().isBlank() ? e.staffName()
                    : f != null ? f.staffName() : null;
            String type = f != null ? f.priceType() : null;
            BigDecimal max = f != null ? f.priceMax() : null;
            items.add(new Item(e.serviceName(), meta(staff, mins, lang),
                    priceText(e.price(), type, max, currency, lang), allStruck, struck));
            if (e.price() == null) totalKnown = false;
            else {
                total = e.price();
                variable = "FROM".equalsIgnoreCase(type) || "RANGE".equalsIgnoreCase(type);
                totalMax = "RANGE".equalsIgnoreCase(type) ? max : variable ? null : total;
            }
        }
        String timeLine = null;
        if (from != null) {
            long mins = to != null ? Duration.between(from, to).toMinutes() : 0;
            timeLine = EmailLocale.time(from) + (to != null ? " – " + EmailLocale.time(to) : "")
                    + (mins > 0 ? " · " + EmailLocale.duration(mins, lang) : "");
        }
        String totalText = !allStruck && totalKnown && total.signum() > 0
                ? (variable ? priceText(total, totalMax != null ? "RANGE" : "FROM", totalMax, currency, lang)
                        : EmailLocale.money(total, currency, lang))
                : null;
        String address = f != null ? f.address() : null;
        return new EmailHtml.Summary(labels(lang),
                date == null ? e.appointmentDate() : EmailLocale.capitalize(EmailLocale.longDate(date, lang)),
                timeLine, salonNameOf(e, Locale.forLanguageTag(lang)), address, items, totalText,
                payAtSalon && !allStruck ? m(lang, "email.summary.payAtSalon") : null);
    }

    private EmailHtml.Labels labels(String lang) {
        return new EmailHtml.Labels(m(lang, "email.label.when"), m(lang, "email.label.where"),
                m(lang, "email.label.services"), m(lang, "email.summary.total"));
    }

    private static String meta(String staff, long minutes, String lang) {
        String d = EmailLocale.duration(minutes, lang);
        if (staff == null || staff.isBlank()) return d.isEmpty() ? null : d;
        return d.isEmpty() ? staff : staff + " · " + d;
    }

    private static boolean paysAtSalon(Facts f) {
        String p = f == null || f.paymentPreference() == null ? "" : f.paymentPreference().toUpperCase(Locale.ROOT);
        return !(p.contains("ONLINE") || p.contains("CARD") || p.contains("PREPAID"));
    }

    private CalendarEvent calendar(BookingNotificationEvent e, Facts f, String salon, String url) {
        LocalDate date = EmailLocale.parseDate(e.appointmentDate());
        LocalTime start = EmailLocale.parseTime(e.startTime());
        LocalTime end = EmailLocale.parseTime(e.endTime());
        List<VisitItem> rows = visit(f);
        if (rows.size() > 1) {
            for (VisitItem v : rows) {
                if ("CANCELLED".equalsIgnoreCase(v.status())) continue;
                if (v.start() != null && (start == null || v.start().isBefore(start))) start = v.start();
                if (v.end() != null && (end == null || v.end().isAfter(end))) end = v.end();
            }
        }
        return new CalendarEvent(f != null ? f.publicId() : String.valueOf(e.bookingId()),
                e.serviceName() + " — " + salon, f != null ? f.address() : null, url, url,
                date, start, end, f != null ? f.timezone() : null);
    }

    /**
     * The HTML (and, for a booking that stands, the calendar file) for a booking email.
     * {@code text} is the plain-text body already rendered for the same event.
     */
    public Rendered renderBooking(BookingNotificationEvent e, String subject, String text) {
        String type = e.eventType() == null ? "BOOKING_UPDATED" : e.eventType();
        Facts f = facts(e.bookingId());
        String lang = lang(e);
        String salon = salonNameOf(e, Locale.forLanguageTag(lang));
        String first = firstName(e.clientName());
        String manage = bookingUrl(f);
        Long businessId = f != null ? f.businessId() : null;
        CalendarEvent cal = calendar(e, f, salon, manage);
        boolean salonPays = paysAtSalon(f);

        String key;
        String button;
        String buttonUrl = manage;
        boolean struck = false;
        boolean withCalendar = true;
        boolean withAnswers = false;
        String noteHeading = m(lang, "email.note.salon");
        switch (type) {
            case "BOOKING_CONFIRMED" -> {
                key = "confirmed";
                button = "email.button.view";
                withAnswers = true;
            }
            case "BOOKING_PENDING" -> {
                key = "pending";
                button = "email.button.view";
                withCalendar = false;
            }
            case "BOOKING_DECLINED" -> {
                key = "declined";
                button = "email.button.rebook";
                buttonUrl = salonUrl(businessId);
                struck = true;
                withCalendar = false;
                noteHeading = m(lang, "email.note.salonMessage");
            }
            case "BOOKING_REMINDER" -> {
                key = "reminder";
                button = "email.button.view";
                withAnswers = true;
            }
            case "BOOKING_CANCELLED" -> {
                key = "cancelled";
                button = "email.button.rebook";
                buttonUrl = salonUrl(businessId);
                struck = true;
                withCalendar = false;
                noteHeading = m(lang, "email.note.salonMessage");
            }
            case "BOOKING_VISIT_CHANGED" -> {
                key = "visitChanged";
                button = "email.button.view";
                noteHeading = m(lang, "email.note.salonMessage");
            }
            case "BOOKING_RESCHEDULED" -> {
                key = "rescheduled";
                button = "email.button.view";
            }
            case "REVIEW_REQUEST" -> {
                key = "review";
                button = "email.button.review";
                withCalendar = false;
                salonPays = false;
            }
            case "PAYMENT_FAILED" -> {
                key = "paymentFailed";
                button = "email.button.payAgain";
                withCalendar = false;
                salonPays = false;
            }
            default -> {
                key = "updated";
                button = "email.button.view";
            }
        }

        // The headline carries the name; the lead does not repeat it.
        String lead = m(lang, "email." + key + ".lead.anon", salon);
        // The headline speaks like a person: "Sabah 14:30-da görüşürük, Aysel".
        LocalDate date = EmailLocale.parseDate(e.appointmentDate());
        LocalTime start = EmailLocale.parseTime(e.startTime());
        if ("BOOKING_VISIT_CHANGED".equals(type) && e.remainingStart() != null) start = EmailLocale.parseTime(e.remainingStart());
        String day = EmailLocale.dayPhrase(date, LocalDate.now(zoneOf(f)), lang);
        String at = "az".equals(lang) ? EmailLocale.azAt(start) : EmailLocale.time(start);
        String headline = EmailLocale.capitalize(named(lang, "email." + key + ".headline", first, day, at,
                EmailLocale.time(start)));
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email." + key + ".preheader", salon), logoUrl())
                .cover(absolute(f != null ? f.coverUrl() : null), salon, f != null ? f.brandColor() : null)
                .kicker(m(lang, "email." + key + ".eyebrow") + " · " + salon)
                .hero(headline, lead);
        if ("PAYMENT_FAILED".equals(type)) doc.paragraph(m(lang, "email.paymentFailed.release"));
        String custom = customParagraph(e, customKind(type));
        if (custom != null) doc.paragraph(custom);   // escaped by EmailHtml, like every other paragraph
        doc.summary(summary(e, f, lang, struck, salonPays));
        doc.note(noteHeading, e.serviceMessage());
        if (withAnswers) doc.answers(m(lang, "email.answers.title"), answers(f));
        doc.button(m(lang, button), buttonUrl);
        List<Link> links = new ArrayList<>();
        if (withCalendar && cal.googleUrl() != null) links.add(new Link(m(lang, "email.link.calendar"), cal.googleUrl()));
        if (!"REVIEW_REQUEST".equals(type) && !"BOOKING_CANCELLED".equals(type) && !"BOOKING_DECLINED".equals(type)) {
            links.add(new Link(m(lang, "email.link.directions"), directionsUrl(f)));
        }
        if ("REVIEW_REQUEST".equals(type)) {
            String again = rebookUrl(e.bookingId());
            if (again != null) links.add(new Link(m(lang, "email.button.rebook"), again));
        }
        if (!manage(buttonUrl, manage) && !"BOOKING_CANCELLED".equals(type) && !"BOOKING_DECLINED".equals(type)) links.add(new Link(m(lang, "email.link.manage"), manage));
        doc.links(links);
        doc.footer(footer(lang, "email.footer.booking", salon, false, null));
        String ics = withCalendar && !"BOOKING_REMINDER".equals(type) ? cal.ics() : null;
        return new Rendered(subject, text, doc.html(), ics);
    }

    private static java.time.ZoneId zoneOf(Facts f) {
        try {
            return f != null && f.timezone() != null && !f.timezone().isBlank()
                    ? java.time.ZoneId.of(f.timezone()) : java.time.ZoneId.of("Asia/Baku");
        } catch (Exception ex) {
            return java.time.ZoneId.of("Asia/Baku");
        }
    }

    private static boolean manage(String buttonUrl, String manageUrl) {
        return manageUrl == null || manageUrl.equals(buttonUrl);
    }

    // ───────────────────────────── HTML: waitlist ─────────────────────────────

    /** #279: the waitlisted customer — there is no booking yet, so the salon comes from the entry. */
    public Rendered renderWaitlist(com.booksy.notification.api.WaitlistNotification n) {
        Long businessId = null;
        String color = null;
        String countryLocale = null;
        String userLocale = null;
        String address = null;
        if (jdbc != null) {
            try {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT b.id, COALESCE(b.brand_color, b.primary_color) AS color, b.address, sc.default_locale, "
                        + "(SELECT u.preferred_locale FROM users u WHERE LOWER(u.email) = LOWER(?) "
                        + " AND u.preferred_locale IS NOT NULL LIMIT 1) AS user_locale "
                        + "FROM waitlist_entries w JOIN businesses b ON b.id = w.business_id "
                        + "LEFT JOIN supported_countries sc ON sc.code = b.country_code WHERE w.id = ?",
                        n.clientEmail(), n.waitlistEntryId());
                if (!rows.isEmpty()) {
                    Map<String, Object> r = rows.get(0);
                    businessId = r.get("id") instanceof Number x ? x.longValue() : null;
                    color = str(r.get("color"));
                    address = str(r.get("address"));
                    countryLocale = str(r.get("default_locale"));
                    userLocale = str(r.get("user_locale"));
                }
            } catch (Exception ex) {
                // the email still goes, in the entry's own language
            }
        }
        String lang = EmailLocale.resolve(userLocale, n.locale(), countryLocale);
        String salon = n.businessName() != null ? n.businessName() : m(lang, "common.us");
        String when = n.preferredDate() == null ? "" : EmailLocale.shortDate(n.preferredDate(), lang);
        String first = firstName(n.clientName());
        if (n.kind() != null) {
            // Waitlist v2: the "you joined" confirmation and the freed-slot offer with a claim link.
            boolean offer = com.booksy.notification.api.WaitlistNotification.OFFER.equals(n.kind());
            String k = offer ? "offer" : "joined";
            String detail = n.offerNote() == null ? "" : n.offerNote();
            String entryRef = null;
            if (jdbc != null && n.waitlistEntryId() != null) {
                try {
                    entryRef = jdbc.queryForObject("SELECT public_id::text FROM waitlist_entries WHERE id = ?",
                            String.class, n.waitlistEntryId());
                } catch (Exception ex) { /* the button falls back to the salon page */ }
            }
            String url = offer && entryRef != null ? base() + "/waitlist/claim/" + entryRef
                    : (offer ? salonUrl(businessId) : base() + "/activity#waitlist");
            String subject2 = m(lang, "waitlist." + k + ".subject", n.serviceName(), salon);
            EmailHtml.Doc d = EmailHtml.doc(lang, subject2, m(lang, "email.waitlist." + k + ".preheader", salon), logoUrl())
                    .cover(coverOf(businessId)[0], salon, color)
                    .kicker(m(lang, "email.waitlist." + k + ".eyebrow") + " · " + salon)
                    .hero(m(lang, "email.waitlist." + k + ".headline"),
                            named(lang, "email.waitlist." + k + ".lead", first, salon, n.serviceName(), detail))
                    .summary(new EmailHtml.Summary(labels(lang),
                            n.preferredDate() == null ? null
                                    : EmailLocale.capitalize(EmailLocale.longDate(n.preferredDate(), lang)),
                            null, salon, address, List.of(new Item(n.serviceName(), null, null)), null, null))
                    .button(m(lang, offer ? "email.button.claim" : "email.button.myWaitlist"), url)
                    .footer(footer(lang, "email.footer.waitlist", salon, false, null));
            String text2 = m(lang, "waitlist." + k + ".body", n.clientName() == null ? "" : n.clientName(),
                    n.serviceName(), salon, detail) + (url == null ? "" : "\n\n" + url);
            return new Rendered(subject2, text2, d.html(), null);
        }
        String subject = m(lang, "waitlist.available.subject", n.serviceName());
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.waitlist.preheader", salon), logoUrl())
                .cover(coverOf(businessId)[0], salon, color)
                .kicker(m(lang, "email.waitlist.eyebrow") + " · " + salon)
                .hero(EmailLocale.capitalize(m(lang, "email.waitlist.headline", when)),
                        named(lang, "email.waitlist.lead", first, salon, when))
                .summary(new EmailHtml.Summary(labels(lang),
                        n.preferredDate() == null ? null
                                : EmailLocale.capitalize(EmailLocale.longDate(n.preferredDate(), lang)),
                        null, salon, address, List.of(new Item(n.serviceName(), null, null)), null, null))
                .button(m(lang, "email.button.bookNow"), salonUrl(businessId))
                .footer(footer(lang, "email.footer.waitlist", salon, false, null));
        String text = m(lang, "waitlist.available.body", n.clientName(), n.serviceName(), when, salon)
                + (businessId == null ? "" : "\n\n" + salonUrl(businessId));
        return new Rendered(subject, text, doc.html(), null);
    }

    // ───────────────────────────── HTML: account and team ─────────────────────────────

    /** Saved language of an account, else the country default of a salon it owns or works at, else English. */
    private String accountLang(String email, Long businessId) {
        return accountLang(email, businessId, null);
    }

    /** As above, with {@code fallback} instead of English when the account has no language and no salon country. */
    private String accountLang(String email, Long businessId, String fallback) {
        if (jdbc == null) return fallback != null ? fallback : "en";
        String user = null;
        String country = null;
        try {
            List<String> l = jdbc.queryForList(
                    "SELECT preferred_locale FROM users WHERE LOWER(email) = LOWER(?) AND preferred_locale IS NOT NULL",
                    String.class, email);
            user = l.isEmpty() ? null : l.get(0);
            List<String> c = businessId != null
                    ? jdbc.queryForList("SELECT sc.default_locale FROM businesses b JOIN supported_countries sc "
                            + "ON sc.code = b.country_code WHERE b.id = ?", String.class, businessId)
                    : jdbc.queryForList("SELECT sc.default_locale FROM users u JOIN businesses b ON b.owner_id = u.id "
                            + "JOIN supported_countries sc ON sc.code = b.country_code WHERE LOWER(u.email) = LOWER(?) "
                            + "ORDER BY b.id LIMIT 1", String.class, email);
            country = c.isEmpty() ? null : c.get(0);
        } catch (Exception ex) {
            // English, as before
        }
        return EmailLocale.resolve(user, null, country != null ? country : fallback);
    }

    /** Whether this address has a booqi account (a guest who wrote to support has none). */
    private boolean hasAccount(String email) {
        if (jdbc == null) return true;
        try {
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE LOWER(email) = LOWER(?)", Long.class, email);
            return n != null && n > 0;
        } catch (Exception ex) {
            return true;
        }
    }

    /** Customers are "sən" in Azerbaijani; owners and staff are "siz". */
    private boolean isBusinessAccount(String email) {
        if (jdbc == null) return false;
        try {
            List<String> r = jdbc.queryForList("SELECT role FROM users WHERE LOWER(email) = LOWER(?)", String.class, email);
            return !r.isEmpty() && r.get(0) != null && !"CUSTOMER".equalsIgnoreCase(r.get(0));
        } catch (Exception ex) {
            return false;
        }
    }

    /** The ".formal" variant of a key where one exists (Azerbaijani "siz"), else the key. */
    private String mf(String lang, boolean formal, String key, Object... args) {
        if (formal) {
            String v = messageSource.getMessage(key + ".formal", args, null, Locale.forLanguageTag(lang));
            if (v != null) return v;
        }
        return m(lang, key, args);
    }

    public Rendered renderPasswordReset(String email, String link, long ttlMinutes) {
        String lang = accountLang(email, null);
        boolean formal = isBusinessAccount(email);
        String subject = mf(lang, formal, "email.reset.subject");
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.reset.preheader"), logoUrl())
                .kicker(mf(lang, formal, "email.reset.eyebrow"))
                .hero(mf(lang, formal, "email.reset.headline"), m(lang, "email.reset.lead", ttlMinutes))
                .button(mf(lang, formal, "email.reset.button"), link)
                .paragraph(mf(lang, formal, "email.reset.ignore"))
                .fallbackLink(mf(lang, formal, "email.button.fallback"), link)
                .footer(footer(lang, "email.footer.account", null, formal, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /** The six-digit code mail: the code in the subject (so it shows in the notification) and as a big block. */
    public Rendered renderEmailCode(String email, String code, String purpose, long ttlMinutes) {
        // A brand-new account has no saved language yet: booqi's market default (az), not English.
        String lang = accountLang(email, null, "az");
        boolean formal = isBusinessAccount(email);
        String kind = "PASSWORD_RESET".equals(purpose) ? "reset" : "verify";
        String subject = m(lang, "email.code.subject", code);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, mf(lang, formal, "email.code." + kind + ".preheader"), logoUrl())
                .kicker(mf(lang, formal, "email.reset.eyebrow"))
                .hero(mf(lang, formal, "email.code." + kind + ".headline"), mf(lang, formal, "email.code." + kind + ".lead"))
                .code(code)
                .paragraph(mf(lang, formal, "email.code.expiry", ttlMinutes))
                .paragraph(mf(lang, formal, "email.code.ignore"))
                .footer(footer(lang, "email.footer.account", null, formal, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    public Rendered renderStaffInvite(String email, String staffName, String salonName, Long businessId,
                                      String link, long ttlDays) {
        String lang = accountLang(email, businessId);
        String color = null;
        if (jdbc != null && businessId != null) {
            try {
                List<String> c = jdbc.queryForList("SELECT COALESCE(brand_color, primary_color) FROM businesses WHERE id = ?",
                        String.class, businessId);
                color = c.isEmpty() ? null : c.get(0);
            } catch (Exception ex) {
                color = null;
            }
        }
        String first = firstName(staffName);
        String subject = m(lang, "email.invite.subject", salonName);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.invite.preheader", salonName), logoUrl())
                .cover(coverOf(businessId)[0], salonName, color)
                .kicker(m(lang, "email.invite.eyebrow") + " · " + salonName)
                .hero(m(lang, "email.invite.headline", salonName), named(lang, "email.invite.lead", first))
                .button(m(lang, "email.invite.button"), link)
                .paragraph(m(lang, "email.invite.expiry", ttlDays))
                .fallbackLink(mf(lang, true, "email.button.fallback"), link);
        appendPhoneApps(doc, lang, email);
        doc.footer(footer(lang, "email.footer.staff", salonName, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /**
     * A salon added this person as a client: "register on booqi" (sign-up prefilled with the email) and the customer
     * phone apps. iOS and Android are plain buttons to the store.
     */
    public Rendered renderClientInvite(String email, String clientName, String salonName, Long businessId) {
        String lang = accountLang(email, businessId, "az");
        String salon = salonName == null || salonName.isBlank() ? "booqi" : salonName.trim();
        String enc = java.net.URLEncoder.encode(email == null ? "" : email.trim(), java.nio.charset.StandardCharsets.UTF_8);
        String register = base() + "/signin?mode=register&email=" + enc;
        String subject = m(lang, "email.clientinvite.subject", salon);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.clientinvite.preheader", salon), logoUrl())
                .kicker(m(lang, "email.clientinvite.eyebrow"))
                .hero(m(lang, "email.clientinvite.headline", salon), named(lang, "email.clientinvite.lead", firstName(clientName), salon))
                .button(m(lang, "email.clientinvite.button"), register)
                .fallbackLink(mf(lang, true, "email.button.fallback"), register);
        appendStoreButtons(doc, lang, "app.customer_ios_url", "app.customer_android_optin_url", "app.customer_android_url");
        doc.footer(footer(lang, "email.footer.account", null, false, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /** Staff invite: "Phone app" section, plain store buttons (Business app). */
    private void appendPhoneApps(EmailHtml.Doc doc, String lang, String email) {
        appendStoreButtons(doc, lang, "app.ios_url", "app.android_optin_url", "app.android_url");
    }

    /**
     * iOS and Android as the official store badges (linked images). Android: the closed-test opt-in link when set, else
     * the Play link; the "your email is added to the test list" explanation shows only when no opt-in link is set.
     */
    private void appendStoreButtons(EmailHtml.Doc doc, String lang, String iosKey, String optinKey, String storeKey) {
        String ios = setting(iosKey);
        String optin = setting(optinKey);
        String android = optin.isEmpty() ? setting(storeKey) : optin;
        if (ios.isEmpty() && android.isEmpty()) return;
        String hub = hubUrl == null ? "" : hubUrl.replaceAll("/+$", "");
        doc.paragraph(m(lang, "email.invite.apps.title"));
        List<EmailHtml.Doc.Badge> badges = new java.util.ArrayList<>();
        if (!ios.isEmpty()) badges.add(new EmailHtml.Doc.Badge(hub + "/badges/app-store-badge-en.png", ios, m(lang, "email.invite.apps.ios")));
        if (!android.isEmpty()) badges.add(new EmailHtml.Doc.Badge(hub + "/badges/google-play-badge-az.png", android, m(lang, "email.invite.apps.android")));
        doc.badges(badges);
        if (!android.isEmpty() && optin.isEmpty()) doc.paragraph(m(lang, "email.invite.apps.androidnote"));
    }

    /** Android closed test: the opt-in (or install) link, one button. */
    public Rendered renderAndroidTesterReady(String email, String name, String link) {
        String lang = accountLang(email, null, "az");
        String subject = m(lang, "email.androidtester.subject");
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.androidtester.preheader"), logoUrl())
                .kicker(m(lang, "email.androidtester.eyebrow"))
                .hero(m(lang, "email.androidtester.headline"), named(lang, "email.androidtester.lead", firstName(name)))
                .button(m(lang, "email.androidtester.button"), link)
                .paragraph(m(lang, "email.androidtester.note"))
                .fallbackLink(mf(lang, true, "email.button.fallback"), link)
                .footer(footer(lang, "email.footer.account", null, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /**
     * LR-16: the owner's welcome after sign-up, or the 72-hour "not bookable yet" reminder:
     * what is still missing, as steps, and one button into the salon panel.
     */
    public Rendered renderSalonOnboarding(String email, Long businessId, String salonName, boolean reminder,
                                          List<String> missing) {
        String lang = accountLang(email, businessId);
        String k = reminder ? "email.onboarding.reminder." : "email.onboarding.welcome.";
        String name = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        String link = panelUrl(businessId, "/calendar");
        String subject = m(lang, k + "subject", name);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, k + "preheader", name), logoUrl())
                .kicker(m(lang, "email.onboarding.eyebrow") + " · " + name)
                .hero(m(lang, k + "headline", name), m(lang, k + "lead"));
        List<String> steps = missing == null ? List.of() : missing;
        if (steps.isEmpty()) {
            doc.paragraph(m(lang, "email.onboarding.ready"));
        } else {
            doc.paragraph(m(lang, "email.onboarding.todo"));
            for (String key : steps) doc.paragraph("• " + m(lang, "email.onboarding.step." + key));
        }
        doc.button(m(lang, "email.onboarding.button"), link)
                .fallbackLink(mf(lang, true, "email.button.fallback"), link)
                .footer(footer(lang, "email.footer.account", null, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /**
     * FG-W5-03: the owner's daily stock digest, the first 20 products by name and a count of the rest,
     * with one button into the hub inventory page.
     */
    public Rendered renderLowStockDigest(String email, Long businessId, String salonName, List<String> products) {
        String lang = accountLang(email, businessId);
        String name = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        String link = panelUrl(businessId, "/inventory");
        int count = products.size();
        String subject = m(lang, "email.lowstock.subject", name, count);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.lowstock.preheader", count), logoUrl())
                .kicker(m(lang, "email.lowstock.eyebrow") + " · " + name)
                .hero(m(lang, "email.lowstock.headline", count), m(lang, "email.lowstock.lead"));
        for (String product : products.subList(0, Math.min(20, count))) {
            doc.paragraph("• " + product);
        }
        if (count > 20) doc.paragraph(m(lang, "email.lowstock.more", count - 20));
        doc.button(m(lang, "email.lowstock.button"), link)
                .fallbackLink(mf(lang, true, "email.button.fallback"), link)
                .footer(footer(lang, "email.footer.account", null, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /**
     * Founder rule 2026-12-02: the decision on a new salon. Approved: one button into booqi Business.
     * Rejected: the reason and the support address. Azerbaijani when the owner has no language yet.
     */
    public Rendered renderBusinessApproval(String email, Long businessId, String salonName, boolean approved, String reason) {
        String lang = accountLang(email, businessId, "az");
        String k = approved ? "email.approval.approved." : "email.approval.rejected.";
        String name = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        String subject = m(lang, k + "subject", name);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, k + "preheader", name), logoUrl())
                .kicker(m(lang, "email.approval.eyebrow") + " · " + name)
                .hero(m(lang, k + "headline", name), m(lang, k + "lead"));
        if (approved) {
            String link = panelUrl(null, "/");
            doc.paragraph(m(lang, "email.approval.approved.next"))
                    .button(m(lang, "email.approval.approved.button"), link)
                    .fallbackLink(mf(lang, true, "email.button.fallback"), link);
        } else {
            if (reason != null && !reason.isBlank()) doc.paragraph(m(lang, "email.approval.rejected.reason", reason.trim()));
            doc.paragraph(m(lang, "email.approval.rejected.contact", supportEmail));
        }
        doc.footer(footer(lang, "email.footer.account", null, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /**
     * Assisted onboarding: "your salon is ready", one button to set a password, then the store links.
     * Azerbaijani when the owner has no language yet.
     */
    public Rendered renderAssistedSalonInvite(String email, String ownerName, Long businessId, String salonName,
                                              String link, long ttlDays, boolean needsName) {
        String lang = accountLang(email, businessId, "az");
        String name = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        // A placeholder name ("Salon Leyla") is not shown as the salon's name: the mail greets the owner and asks for the real one.
        String k = needsName ? "email.assisted.noname." : "email.assisted.";
        String subject = m(lang, k + "subject", name);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, k + "preheader", name), logoUrl())
                .kicker(needsName ? m(lang, "email.assisted.eyebrow") : m(lang, "email.assisted.eyebrow") + " · " + name)
                .hero(m(lang, k + "headline", name), named(lang, k + "lead", firstName(ownerName)))
                .button(m(lang, "email.assisted.button"), link)
                .paragraph(m(lang, "email.assisted.expiry", ttlDays));
        if (needsName) doc.paragraph(m(lang, "email.assisted.noname.setname"));
        doc
                .fallbackLink(mf(lang, true, "email.button.fallback"), link);
        appendStoreButtons(doc, lang, "app.ios_url", "app.android_optin_url", "app.android_url");
        doc.footer(footer(lang, "email.footer.account", null, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /**
     * Assisted onboarding for an owner who already has a booqi account: the salon is attached, so the mail only says
     * so and opens the sign-in (no password link). Same store buttons as the other invites.
     */
    public Rendered renderAssistedSalonReadyExisting(String email, String ownerName, Long businessId, String salonName,
                                                     String signInLink) {
        String lang = accountLang(email, businessId, "az");
        String name = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        String subject = m(lang, "email.assisted.existing.subject", name);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.assisted.existing.preheader", name), logoUrl())
                .kicker(m(lang, "email.assisted.eyebrow") + " · " + name)
                .hero(m(lang, "email.assisted.existing.headline", name), named(lang, "email.assisted.existing.lead", firstName(ownerName)))
                .button(m(lang, "email.assisted.existing.button"), signInLink)
                .paragraph(m(lang, "email.assisted.existing.note"))
                .fallbackLink(mf(lang, true, "email.button.fallback"), signInLink);
        appendStoreButtons(doc, lang, "app.ios_url", "app.android_optin_url", "app.android_url");
        doc.footer(footer(lang, "email.footer.account", null, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    private String setting(String key) {
        if (jdbc == null) return "";
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
            return v.isEmpty() || v.get(0) == null ? "" : v.get(0).trim();
        } catch (Exception ex) {
            return "";
        }
    }

    /** The language of a purchase email: the buyer's pick (az/en/ru), else the salon country's, else English. */
    private String purchaseLang(String locale, Long businessId) {
        String country = null;
        try {
            if (jdbc != null && businessId != null) {
                List<String> c = jdbc.queryForList("SELECT sc.default_locale FROM businesses b JOIN supported_countries sc "
                        + "ON sc.code = b.country_code WHERE b.id = ?", String.class, businessId);
                country = c.isEmpty() ? null : c.get(0);
            }
        } catch (Exception ex) {
            // English, as elsewhere
        }
        return EmailLocale.resolve(null, locale, country);
    }

    private static String money(java.math.BigDecimal amount, String currency) {
        return "%.2f %s".formatted(amount, currency == null ? "" : currency).trim();
    }

    /** FG-W6-05: the gift card, to whoever it was bought for. The code is in the body, in a language they read. */
    public Rendered renderGiftCardReceived(String email, Long businessId, String salonName, String recipientName,
                                           String buyerName, String message, java.math.BigDecimal amount,
                                           String currency, String code, String locale) {
        String lang = purchaseLang(locale, businessId);
        String salon = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        String from = buyerName == null || buyerName.isBlank() ? m(lang, "email.giftcard.someone") : buyerName.strip();
        String value = money(amount, currency);
        String subject = m(lang, "email.giftcard.subject", from, salon);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.giftcard.preheader", value, salon), logoUrl())
                .kicker(m(lang, "email.giftcard.eyebrow") + " · " + salon)
                .hero(m(lang, "email.giftcard.headline", recipientName == null ? "" : recipientName.strip(), value),
                        m(lang, "email.giftcard.lead", from, salon));
        if (message != null && !message.isBlank()) doc.paragraph("\u201c" + message.strip() + "\u201d");
        doc.paragraph(m(lang, "email.giftcard.code") + ": " + code);
        doc.paragraph(m(lang, "email.giftcard.how", salon));
        String link = salonUrl(businessId);
        if (link != null) {
            doc.button(m(lang, "email.giftcard.button", salon), link)
                    .fallbackLink(mf(lang, true, "email.button.fallback"), link);
        }
        doc.footer(footer(lang, "email.footer.support", null, false, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /** FG-W6-09: the order is paid. */
    public Rendered renderShopOrderPaid(String email, Long businessId, String salonName, String orderRef,
                                        List<String> lines, java.math.BigDecimal total, String currency, String locale) {
        String lang = purchaseLang(locale, businessId);
        String salon = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        String subject = m(lang, "email.shoporder.paid.subject", salon);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.shoporder.paid.preheader", salon), logoUrl())
                .kicker(m(lang, "email.shoporder.eyebrow") + " · " + salon)
                .hero(m(lang, "email.shoporder.paid.headline"), m(lang, "email.shoporder.paid.lead", salon));
        for (String line : lines) doc.paragraph("\u2022 " + line);
        doc.paragraph(m(lang, "email.shoporder.total", money(total, currency)));
        doc.paragraph(m(lang, "email.shoporder.ref", orderRef));
        String link = salonUrl(businessId);
        if (link != null) {
            doc.button(m(lang, "email.shoporder.button"), link)
                    .fallbackLink(mf(lang, true, "email.button.fallback"), link);
        }
        doc.footer(footer(lang, "email.footer.account", null, false, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /** FG-W6-09: the order is ready for pick-up. */
    public Rendered renderShopOrderReady(String email, Long businessId, String salonName, String orderRef,
                                         String locale) {
        String lang = purchaseLang(locale, businessId);
        String salon = salonName == null || salonName.isBlank() ? "booqi" : salonName;
        String subject = m(lang, "email.shoporder.ready.subject", salon);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.shoporder.ready.preheader", salon), logoUrl())
                .kicker(m(lang, "email.shoporder.eyebrow") + " · " + salon)
                .hero(m(lang, "email.shoporder.ready.headline"), m(lang, "email.shoporder.ready.lead", salon));
        doc.paragraph(m(lang, "email.shoporder.ref", orderRef));
        String link = salonUrl(businessId);
        if (link != null) {
            doc.button(m(lang, "email.shoporder.button"), link)
                    .fallbackLink(mf(lang, true, "email.button.fallback"), link);
        }
        doc.footer(footer(lang, "email.footer.account", null, false, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /** FG-W4-04: a new message from the other side. The text itself is never in the email. */
    public Rendered renderNewMessage(String email, Long businessId, String senderName, boolean toSalon, String conversationId) {
        String lang = accountLang(email, toSalon ? businessId : null);
        String who = senderName == null || senderName.isBlank() ? m(lang, "email.message.someone") : senderName.strip();
        String link = toSalon
                ? panelUrl(businessId, "/inbox")
                : base() + "/messages/" + conversationId;
        String subject = m(lang, "email.message.subject", who);
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "email.message.preheader", who), logoUrl())
                .kicker(m(lang, "email.message.eyebrow"))
                .hero(m(lang, "email.message.headline", who), m(lang, "email.message.lead"));
        doc.button(m(lang, "email.message.button"), link)
                .fallbackLink(mf(lang, true, "email.button.fallback"), link)
                .footer(footer(lang, "email.footer.account", null, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /**
     * A plain-text email someone else wrote (support replies, platform broadcasts) in booqi's
     * layout, with the footer in the recipient's own language.
     */
    public Rendered renderPlain(String email, String subject, String body) {
        return renderPlain(email, subject, body, null);
    }

    /** With a signed unsubscribe link: it goes in the text, and EmailTemplate lifts it into the footer. */
    public Rendered renderPlain(String email, String subject, String body, String unsubscribeUrl) {
        String lang = accountLang(email, null);
        if (unsubscribeUrl != null) {
            body = body.stripTrailing() + "\n\n" + m(lang, "email.footer.unsubscribe") + ": " + unsubscribeUrl;
        }
        boolean formal = isBusinessAccount(email);
        String html = EmailTemplate.html(subject, body, base(), lang,
                footer(lang, hasAccount(email) ? "email.footer.account" : "email.footer.support", null, formal, null),
                m(lang, "email.button.open"));
        return new Rendered(subject, body, html, null);
    }

    /** A salon's own campaign to customers who agreed to offers: their words in our layout. */
    public Rendered renderSalonCampaign(String email, Long businessId, String salonName, String subject, String body) {
        String lang = accountLang(email, businessId);
        String color = null;
        if (jdbc != null && businessId != null) {
            try {
                List<String> c = jdbc.queryForList("SELECT COALESCE(brand_color, primary_color) FROM businesses WHERE id = ?",
                        String.class, businessId);
                color = c.isEmpty() ? null : c.get(0);
            } catch (Exception ex) {
                color = null;
            }
        }
        String title = subject == null || subject.isBlank() ? salonName : subject;
        String unsubscribe = base() + "/profile";
        String preheader = body == null ? "" : body.strip().lines().findFirst().orElse("");
        EmailHtml.Doc doc = EmailHtml.doc(lang, title, preheader, logoUrl())
                .cover(coverOf(businessId)[0], salonName, color)
                .kicker(m(lang, "email.campaign.eyebrow", salonName))
                .hero(title, null)
                .paragraph(body)
                .button(m(lang, "email.button.bookNow"), salonUrl(businessId))
                .footer(footer(lang, "email.footer.marketing", salonName, false, unsubscribe));
        return new Rendered(title, doc.text(), doc.html(), null);
    }

    /**
     * LR-01: "a customer booked / cancelled / moved a booking" for the salon's owner or staff
     * member, in that person's language (saved locale, else the salon country's). The button
     * opens the hub calendar on that day.
     */
    public Rendered renderSalonAlert(String email, com.booksy.notification.api.SalonBookingAlert a, String services,
                                     LocalTime start, LocalTime end, BigDecimal price) {
        String lang = accountLang(email, a.businessId());
        String kind = a.kind() == null ? "new" : a.kind().toLowerCase(Locale.ROOT);
        String key = "salon.alert." + kind;
        Facts f = facts(a.bookingId());
        String client = a.clientName() == null || a.clientName().isBlank() ? m(lang, "salon.alert.guest") : a.clientName().trim();
        String service = services == null || services.isBlank() ? "" : services;
        String date = a.date() == null ? "" : EmailLocale.shortDate(a.date(), lang);
        String time = EmailLocale.time(start);
        String subject = m(lang, key + ".subject", client, service, date, time);
        if (subject.length() > 250) subject = subject.substring(0, 249) + "…";
        String when = (a.date() == null ? "" : EmailLocale.capitalize(EmailLocale.longDate(a.date(), lang)))
                + (start == null ? "" : ", " + EmailLocale.time(start) + (end == null ? "" : "–" + EmailLocale.time(end)));
        List<Row> rows = new ArrayList<>();
        rows.add(new Row(m(lang, "salon.alert.label.client"), client));
        if (!service.isEmpty()) rows.add(new Row(m(lang, "salon.alert.label.service"), service));
        if (f != null && f.staffName() != null && !f.staffName().isBlank()) {
            rows.add(new Row(m(lang, "salon.alert.label.staff"), f.staffName()));
        }
        if (!when.isBlank()) rows.add(new Row(m(lang, "salon.alert.label.when"), when));
        if (price != null && price.signum() > 0) {
            // FROM / RANGE: the booked price is the minimum; the salon sets the final one at the till.
            boolean variable = f != null && (isVariable(f.priceType())
                    || visit(f).stream().anyMatch(v -> isVariable(v.priceType())));
            rows.add(new Row(m(lang, "salon.alert.label.price"), variable
                    ? m(lang, "email.price.from", EmailLocale.money(price, currencyOf(f), lang))
                    : EmailLocale.money(price, currencyOf(f), lang)));
        }
        if (com.booksy.notification.api.SalonBookingAlert.LATE.equals(a.kind())
                && a.cancelReason() != null && !a.cancelReason().isBlank()) {
            rows.add(new Row(m(lang, "salon.alert.label.late"), m(lang, "salon.alert.late.minutes", a.cancelReason().trim())));
        } else if (a.cancelReason() != null && !a.cancelReason().isBlank()) {
            rows.add(new Row(m(lang, "salon.alert.label.reason"), a.cancelReason().trim()));
        }
        String url = panelUrl(a.businessId(), "/calendar" + (a.date() == null ? "" : "?date=" + a.date()));
        String salon = f != null && f.businessName() != null ? f.businessName() : "";
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, key + ".headline", client), logoUrl())
                .kicker(salon.isEmpty() ? m(lang, "salon.alert.eyebrow") : m(lang, "salon.alert.eyebrow") + " · " + salon)
                .hero(m(lang, key + ".headline", client), m(lang, key + ".lead"))
                .answers(m(lang, "salon.alert.details"), rows)
                .button(m(lang, "salon.alert.button"), url)
                .footer(footer(lang, "email.footer.salonAlert", salon.isEmpty() ? "booqi" : salon, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }

    /** Waitlist v2: tells the salon (owner / the master) that someone joined its waitlist. */
    public Rendered renderWaitlistSalon(String email, com.booksy.notification.api.WaitlistNotification n,
                                        Long businessId) {
        String lang = accountLang(email, businessId);
        String client = n.clientName() == null || n.clientName().isBlank() ? m(lang, "salon.alert.guest") : n.clientName().trim();
        String service = n.serviceName() == null ? "" : n.serviceName();
        String detail = n.offerNote() == null ? "" : n.offerNote();
        String subject = m(lang, "salon.waitlist.subject", client, service, detail);
        if (subject.length() > 250) subject = subject.substring(0, 249) + "…";
        List<Row> rows = new ArrayList<>();
        rows.add(new Row(m(lang, "salon.alert.label.client"), client));
        if (!service.isEmpty()) rows.add(new Row(m(lang, "salon.alert.label.service"), service));
        if (!detail.isBlank()) rows.add(new Row(m(lang, "salon.alert.label.when"), detail));
        if (n.clientPhone() != null && !n.clientPhone().isBlank()) rows.add(new Row(m(lang, "salon.waitlist.label.phone"), n.clientPhone()));
        String url = panelUrl(businessId, "/calendar" + (n.preferredDate() == null ? "" : "?date=" + n.preferredDate()));
        String salon = n.businessName() == null ? "" : n.businessName();
        EmailHtml.Doc doc = EmailHtml.doc(lang, subject, m(lang, "salon.waitlist.headline", client), logoUrl())
                .kicker(salon.isEmpty() ? m(lang, "salon.waitlist.eyebrow") : m(lang, "salon.waitlist.eyebrow") + " · " + salon)
                .hero(m(lang, "salon.waitlist.headline", client), m(lang, "salon.waitlist.lead"))
                .answers(m(lang, "salon.alert.details"), rows)
                .button(m(lang, "salon.alert.button"), url)
                .footer(footer(lang, "email.footer.salonAlert", salon.isEmpty() ? "booqi" : salon, true, null));
        return new Rendered(subject, doc.text(), doc.html(), null);
    }
}

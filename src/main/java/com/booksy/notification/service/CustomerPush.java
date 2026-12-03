package com.booksy.notification.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.booksy.notification.api.WaitlistNotification;
import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Native push to the customer app: short Azerbaijani text plus the data the app needs on tap
 * ({@code type}, ids, {@code route}). The one place that decides what a customer push says.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CustomerPush {

    private static final ObjectMapper JSON = new ObjectMapper();

    public record Msg(String title, String body) {}

    private final PushNotificationSender sender;
    private final CustomerNotificationPrefs prefs;
    private final PublicIds publicIds;
    private final JdbcTemplate jdbc;

    // The salon's channel set (admin override); absent in unit tests, which keep the plain path.
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private NotificationChannelPolicy policy;

    /** Title and body of a booking event, or null for a kind that has no customer push. */
    public static Msg bookingMsg(BookingNotificationEvent e) {
        return bookingMsg(e, null);
    }

    /** What the customer's own phone is told about a visit: the first start and how many services it has. */
    record Visit(UUID firstBookingId, int services, String firstStart) {}

    static Msg bookingMsg(BookingNotificationEvent e, Visit v) {
        String type = e.eventType() == null ? "" : e.eventType();
        if (e.selfService() && v != null && v.services() > 1) {
            String more = "+" + (v.services() - 1) + " xidmət";
            String start = v.firstStart() == null ? e.startTime() : v.firstStart();
            String at = join(" ", e.appointmentDate(), start == null || start.length() < 5 ? start : start.substring(0, 5));
            switch (type) {
                case "BOOKING_CONFIRMED" -> { return new Msg("Rezerviniz təsdiqləndi", join(" · ", e.businessName(), at, more)); }
                case "BOOKING_PENDING" -> { return new Msg("Sorğunuz göndərildi", join(" · ", e.businessName(), at, more)); }
                default -> { }
            }
        }
        String when = join(" ", e.appointmentDate(), e.startTime() == null || e.startTime().length() < 5 ? e.startTime() : e.startTime().substring(0, 5));
        String what = join(" · ", e.businessName(), e.serviceName());
        return switch (type) {
            case "BOOKING_CONFIRMED" -> new Msg(e.selfService() ? "Rezerviniz təsdiqləndi" : "Rezerv təsdiqləndi", join(" · ", what, when));
            case "BOOKING_PENDING" -> new Msg("Sorğunuz göndərildi", e.businessName() == null || e.businessName().isBlank()
                    ? "Salon təsdiqləyən kimi xəbər verəcəyik" : e.businessName() + " təsdiqləyən kimi xəbər verəcəyik");
            case "BOOKING_CANCELLED" -> new Msg("Rezerv ləğv edildi", join(" · ", what, when));
            case "BOOKING_DECLINED" -> new Msg("Rezerv qəbul edilmədi", what);
            case "BOOKING_RESCHEDULED", "BOOKING_UPDATED" -> new Msg("Rezervin vaxtı dəyişdi", join(" · ", what, when));
            case "BOOKING_VISIT_CHANGED" -> new Msg("Rezervdə dəyişiklik", join(" · ", what, when));
            case "BOOKING_REMINDER" -> new Msg("Görüşünüz yaxınlaşır", join(" · ", when, what));
            case "REVIEW_REQUEST" -> new Msg("Görüş necə keçdi?", join(" · ", e.businessName(), "rəy bildirin"));
            case "PAYMENT_FAILED" -> new Msg("Ödəniş alınmadı", what);
            default -> null;
        };
    }

    static String channelOf(String type) {
        return switch (type) {
            case "NEW_MESSAGE" -> "messages";
            case "REVIEW_REQUEST" -> "general";
            default -> type.startsWith("BOOKING_") || "PAYMENT_FAILED".equals(type) ? "bookings" : "general";
        };
    }

    private String pub(PublicIdKind kind, Long id) {
        if (id == null) return null;
        try {
            return publicIds.toPublic(kind, id).toString();
        } catch (RuntimeException ex) {
            return null;   // no public id: leave the field out rather than send an id the app cannot use
        }
    }

    /** Push payload with the public ids the customer API uses ({@code bookingId} = the booking's UUID, {@code salonId} = the salon's UUID). */
    public Map<String, String> data(String type, Long bookingId, Long salonId, String conversationId) {
        return data(type, bookingId, null, salonId, conversationId);
    }

    Map<String, String> data(String type, Long bookingId, UUID bookingPublic, Long salonId, String conversationId) {
        String b = bookingPublic != null ? bookingPublic.toString() : pub(PublicIdKind.APPOINTMENT, bookingId);
        String s = pub(PublicIdKind.BUSINESS, salonId);
        Map<String, String> d = new LinkedHashMap<>();
        d.put("type", type);
        if (b != null) d.put("bookingId", b);
        if (s != null) d.put("salonId", s);
        if (conversationId != null) d.put("conversationId", conversationId);
        if ("NEW_MESSAGE".equals(type) && conversationId != null) d.put("route", "/account/chat?c=" + conversationId);
        else if ((type.startsWith("BOOKING_") || "PAYMENT_FAILED".equals(type)) && b != null) d.put("route", "/booking/" + b);
        return d;
    }

    /** A booking event for the customer; {@code legacy*} is what browsers and old Expo builds keep getting. */
    public boolean booking(BookingNotificationEvent e, Long salonId, String legacyTitle, String legacyBody) {
        Visit v = e.selfService() ? visitOf(e.bookingId()) : null;
        Msg m = bookingMsg(e, v);
        if (m == null) return false;   // their own action is confirmed to them too: selfService only changes the wording
        return sendNow(e.clientEmail(), e.eventType(), m, legacyTitle, legacyBody,
                data(e.eventType(), e.bookingId(), v == null ? null : v.firstBookingId(), salonId, null), salonId, !e.selfService());
    }

    /** The visit this booking belongs to (cart / basket): its first booking and live service count; null for a single booking. */
    private Visit visitOf(Long bookingId) {
        if (bookingId == null) return null;
        try {
            List<java.util.Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT a.public_id, a.start_time::text AS st, a.status FROM appointments a WHERE a.visit_id = "
                            + "(SELECT visit_id FROM appointments WHERE id = ?) ORDER BY a.start_time, a.id", bookingId);
            List<java.util.Map<String, Object>> live = rows.stream()
                    .filter(r -> !"CANCELLED".equalsIgnoreCase(String.valueOf(r.get("status")))).toList();
            if (live.isEmpty()) return null;
            Object pid = live.get(0).get("public_id");
            UUID first = pid instanceof UUID u ? u : pid == null ? null : UUID.fromString(String.valueOf(pid));
            return new Visit(first, live.size(), String.valueOf(live.get(0).get("st")));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** A slot opened or was offered; the customer joining the list is their own action and stays quiet. */
    public boolean waitlist(WaitlistNotification n, String legacyTitle, String legacyBody) {
        if (WaitlistNotification.JOINED.equals(n.kind())) return false;
        boolean offer = WaitlistNotification.OFFER.equals(n.kind());
        String type = offer ? "WAITLIST_OFFER" : "WAITLIST_AVAILABLE";
        Msg m = new Msg(offer ? "Sizə vaxt ayrıldı" : "Boş vaxt açıldı", join(" · ", n.businessName(), n.serviceName()));
        return sendNow(n.clientEmail(), type, m, legacyTitle, legacyBody, data(type, null, n.businessId(), null), n.businessId(), true);
    }

    /** A new chat message from the salon. */
    public void newMessage(String email, Long salonId, String salonName, String conversationId, String text) {
        if (email == null || !prefs.allows(email, "MESSAGES", "push")) return;
        Msg m = new Msg(salonName == null || salonName.isBlank() ? "Yeni mesaj" : salonName, preview(text, "Sizə yeni mesaj göndərdi"));
        send(email, "NEW_MESSAGE", m, m.title(), m.body(), data("NEW_MESSAGE", null, salonId, conversationId), salonId, true);
    }

    public void giftCardReceived(String email, Long salonId, String salonName, String buyerName) {
        Msg m = new Msg("Hədiyyə kartı aldınız", buyerName == null || buyerName.isBlank()
                ? join(" · ", salonName, "hədiyyə kartı") : buyerName + " sizə hədiyyə kartı göndərdi");
        send(email, "GIFT_CARD_RECEIVED", m, m.title(), m.body(), data("GIFT_CARD_RECEIVED", null, salonId, null), salonId, true);
    }

    public void shopOrderReady(String email, Long salonId, String salonName) {
        Msg m = new Msg("Sifarişiniz hazırdır", join(" · ", salonName, "götürə bilərsiniz"));
        send(email, "SHOP_ORDER_READY", m, m.title(), m.body(), data("SHOP_ORDER_READY", null, salonId, null), salonId, true);
    }

    private void send(String email, String type, Msg m, String legacyTitle, String legacyBody, Map<String, String> data,
                      Long salonId, boolean inbox) {
        if (email == null || email.isBlank()) return;
        if (pushAllowed(salonId)) sender.sendToCustomer(email, channelOf(type), m.title(), m.body(), legacyTitle, legacyBody, data);
        if (inbox) inbox(email, type, m.title(), m.body(), data, salonId);
    }

    /** Booking and waitlist pushes run on the notification thread; true when a phone took the push (else the caller sends email). */
    private boolean sendNow(String email, String type, Msg m, String legacyTitle, String legacyBody, Map<String, String> data,
                            Long salonId, boolean inbox) {
        if (email == null || email.isBlank()) return false;
        boolean delivered = pushAllowed(salonId)
                && sender.sendToCustomerNow(email, channelOf(type), m.title(), m.body(), legacyTitle, legacyBody, data);
        if (inbox) inbox(email, type, m.title(), m.body(), data, salonId);
        return delivered;
    }

    /** The admin can close push for a salon; without a policy bean (unit tests) it is open. */
    private boolean pushAllowed(Long salonId) {
        return policy == null || salonId == null || policy.pushAllowed(salonId);
    }

    /**
     * One inbox row per customer push (not per device), same text and data as the push. The customer's own
     * push switch is already applied by the callers before a push is sent. Never throws.
     */
    public void inbox(String email, String type, String title, String body, Map<String, String> data, Long salonId) {
        if (email == null || email.isBlank() || title == null || title.isBlank()) return;
        try {
            jdbc.update("INSERT INTO inbox_notifications (owner_email, business_id, type, title, body, data) VALUES (?,?,?,?,?,?)",
                    email.trim().toLowerCase(Locale.ROOT), salonId, clip(type, 40), clip(title, 200), clip(body, 1000),
                    data == null ? null : JSON.writeValueAsString(data));
        } catch (Exception ex) {
            log.warn("Customer inbox row failed: {}", ex.toString());
        }
    }

    private static String clip(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    /** The message text on one line, at most ~120 characters; {@code fallback} when there is no text. */
    public static String preview(String text, String fallback) {
        if (text == null) return fallback;
        String s = text.replaceAll("\\s+", " ").strip();
        if (s.isEmpty()) return fallback;
        return s.length() <= 120 ? s : s.substring(0, 119).stripTrailing() + "\u2026";
    }

    private static String join(String sep, String... parts) {
        return Stream.of(parts).filter(s -> s != null && !s.isBlank()).collect(Collectors.joining(sep));
    }
}

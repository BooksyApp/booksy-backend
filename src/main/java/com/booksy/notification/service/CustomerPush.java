package com.booksy.notification.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import com.booksy.notification.api.WaitlistNotification;
import com.booksy.notification.dto.BookingNotificationEvent;

/**
 * Native push to the customer app: short Azerbaijani text plus the data the app needs on tap
 * ({@code type}, ids, {@code route}). The one place that decides what a customer push says.
 */
@Component
@RequiredArgsConstructor
public class CustomerPush {

    public record Msg(String title, String body) {}

    private final PushNotificationSender sender;
    private final CustomerNotificationPrefs prefs;

    /** Title and body of a booking event, or null for a kind that has no customer push. */
    public static Msg bookingMsg(BookingNotificationEvent e) {
        String type = e.eventType() == null ? "" : e.eventType();
        String when = join(" ", e.appointmentDate(), e.startTime() == null || e.startTime().length() < 5 ? e.startTime() : e.startTime().substring(0, 5));
        String what = join(" · ", e.businessName(), e.serviceName());
        return switch (type) {
            case "BOOKING_CONFIRMED" -> new Msg("Rezerv təsdiqləndi", join(" · ", what, when));
            case "BOOKING_CANCELLED" -> new Msg("Rezerv ləğv edildi", join(" · ", what, when));
            case "BOOKING_DECLINED" -> new Msg("Rezerv qəbul edilmədi", what);
            case "BOOKING_RESCHEDULED", "BOOKING_UPDATED" -> new Msg("Rezervin vaxtı dəyişdi", join(" · ", what, when));
            case "BOOKING_VISIT_CHANGED" -> new Msg("Rezervdə dəyişiklik", join(" · ", what, when));
            case "BOOKING_REMINDER" -> new Msg("Görüşünüz yaxınlaşır", join(" · ", when, what));
            case "REVIEW_REQUEST" -> new Msg("Görüş necə keçdi?", join(" · ", e.businessName(), "rəy bildirin"));
            case "PAYMENT_FAILED" -> new Msg("Ödəniş alınmadı", what);
            default -> null;   // BOOKING_PENDING is the customer's own request: no push
        };
    }

    static String channelOf(String type) {
        return switch (type) {
            case "NEW_MESSAGE" -> "messages";
            case "REVIEW_REQUEST" -> "general";
            default -> type.startsWith("BOOKING_") || "PAYMENT_FAILED".equals(type) ? "bookings" : "general";
        };
    }

    public static Map<String, String> data(String type, Long bookingId, Long salonId, String conversationId) {
        Map<String, String> d = new LinkedHashMap<>();
        d.put("type", type);
        if (bookingId != null) d.put("bookingId", String.valueOf(bookingId));
        if (salonId != null) d.put("salonId", String.valueOf(salonId));
        if (conversationId != null) d.put("conversationId", conversationId);
        if ("NEW_MESSAGE".equals(type) && conversationId != null) d.put("route", "/account/chat?c=" + conversationId);
        else if (type.startsWith("BOOKING_") && bookingId != null) d.put("route", "/booking/" + bookingId);
        else if ("PAYMENT_FAILED".equals(type) && bookingId != null) d.put("route", "/booking/" + bookingId);
        return d;
    }

    /** A booking event for the customer; {@code legacy*} is what browsers and old Expo builds keep getting. */
    public void booking(BookingNotificationEvent e, Long salonId, String legacyTitle, String legacyBody) {
        Msg m = bookingMsg(e);
        if (m == null || e.selfService()) return;
        send(e.clientEmail(), e.eventType(), m, legacyTitle, legacyBody, data(e.eventType(), e.bookingId(), salonId, null));
    }

    /** A slot opened or was offered; the customer joining the list is their own action and stays quiet. */
    public void waitlist(WaitlistNotification n, String legacyTitle, String legacyBody) {
        if (WaitlistNotification.JOINED.equals(n.kind())) return;
        boolean offer = WaitlistNotification.OFFER.equals(n.kind());
        String type = offer ? "WAITLIST_OFFER" : "WAITLIST_AVAILABLE";
        Msg m = new Msg(offer ? "Sizə vaxt ayrıldı" : "Boş vaxt açıldı", join(" · ", n.businessName(), n.serviceName()));
        send(n.clientEmail(), type, m, legacyTitle, legacyBody, data(type, null, n.businessId(), null));
    }

    /** A new chat message from the salon. */
    public void newMessage(String email, Long salonId, String salonName, String conversationId, String text) {
        if (email == null || !prefs.allows(email, "MESSAGES", "push")) return;
        Msg m = new Msg(salonName == null || salonName.isBlank() ? "Yeni mesaj" : salonName, preview(text, "Sizə yeni mesaj göndərdi"));
        send(email, "NEW_MESSAGE", m, m.title(), m.body(), data("NEW_MESSAGE", null, salonId, conversationId));
    }

    public void giftCardReceived(String email, Long salonId, String salonName, String buyerName) {
        Msg m = new Msg("Hədiyyə kartı aldınız", buyerName == null || buyerName.isBlank()
                ? join(" · ", salonName, "hədiyyə kartı") : buyerName + " sizə hədiyyə kartı göndərdi");
        send(email, "GIFT_CARD_RECEIVED", m, m.title(), m.body(), data("GIFT_CARD_RECEIVED", null, salonId, null));
    }

    public void shopOrderReady(String email, Long salonId, String salonName) {
        Msg m = new Msg("Sifarişiniz hazırdır", join(" · ", salonName, "götürə bilərsiniz"));
        send(email, "SHOP_ORDER_READY", m, m.title(), m.body(), data("SHOP_ORDER_READY", null, salonId, null));
    }

    private void send(String email, String type, Msg m, String legacyTitle, String legacyBody, Map<String, String> data) {
        if (email == null || email.isBlank()) return;
        sender.sendToCustomer(email, channelOf(type), m.title(), m.body(), legacyTitle, legacyBody, data);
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

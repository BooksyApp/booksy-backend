package com.booksy.booking.service;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * What a booking's payment is called in Stripe, and everything known about it.
 *
 * <p>Both payment paths used to label a charge with the booking's primary key and nothing
 * else — {@code "Booking #8412"} as the Checkout line item, no description at all on an
 * off-session PaymentIntent, and two metadata keys. The Stripe dashboard was therefore a
 * list of numbers: no salon, no service, no customer. Answering "what is this charge",
 * reconciling a payout, or finding the payment behind a complaint all meant copying an id
 * into a database and running a query.
 *
 * <p>So the metadata here is deliberately generous. Every field costs nothing to send and
 * the alternative — going back to the database, at the moment something has gone wrong,
 * for a booking that may since have been cancelled or edited — costs a great deal. What is
 * attached is what was true when the money moved, which is also the only version that
 * matters in a dispute.
 *
 * <p>Shared between the two paths because they are the same payment: a customer whose
 * saved card is declined pays for the identical booking on a Checkout page a second later,
 * and those two lines sitting next to each other in Stripe should read alike.
 */
final class BookingChargeLabel {

    private BookingChargeLabel() {}

    /** Stripe truncates a description at 350 characters, and a metadata value at 500. */
    private static final int MAX_DESCRIPTION = 350;
    private static final int MAX_VALUE = 500;

    /**
     * The booking, its salon, its staff member and its customer.
     *
     * <p>Empty when the booking cannot be read: an unlabelled charge is a far better
     * outcome than a failed one, so nothing here throws.
     */
    static Map<String, Object> context(JdbcTemplate jdbc, long bookingId) {
        try {
            return jdbc.queryForMap(
                    "SELECT a.business_id, a.staff_id, a.service_id, a.client_id, "
                    + "a.service_name, a.client_name, a.client_email, a.client_phone, "
                    + "a.appointment_date, a.start_time, a.end_time, a.status, a.payment_status, "
                    + "a.price, a.deposit_amount, a.deposit_paid, a.timezone, "
                    + "b.name AS business_name, b.country_code, b.currency AS business_currency, "
                    + "s.name AS staff_name "
                    + "FROM appointments a "
                    + "LEFT JOIN businesses b ON b.id = a.business_id "
                    + "LEFT JOIN staff s ON s.id = a.staff_id "
                    + "WHERE a.id = ?", bookingId);
        } catch (Exception e) {
            return Map.of();
        }
    }

    /**
     * One line describing the charge.
     *
     * <p>Salon first, because that is what somebody scanning a list of payments is looking
     * for. Missing parts are dropped rather than printed empty, so a booking with no
     * service name reads as a short description and not a row of separators. The booking
     * number goes last and survives truncation, because it is the part that resolves an
     * argument.
     *
     * @param kind "Deposit" or "Payment" — which of the two this is
     */
    static String describe(long bookingId, Map<String, Object> ctx, String kind) {
        StringBuilder out = new StringBuilder(kind == null || kind.isBlank() ? "Payment" : kind);
        append(out, ctx.get("business_name"));
        append(out, ctx.get("service_name"));
        append(out, ctx.get("appointment_date"));
        append(out, ctx.get("client_name"));
        String tail = " (booking #" + bookingId + ")";
        if (out.length() + tail.length() > MAX_DESCRIPTION) {
            out.setLength(Math.max(0, MAX_DESCRIPTION - tail.length()));
        }
        return out.append(tail).toString();
    }

    /**
     * Everything worth knowing about the charge, as Stripe metadata.
     *
     * <p>Keys are camelCase and stable: they are searched on in the Stripe dashboard and
     * read by whoever is looking into a failed payment, so renaming one later breaks a
     * habit rather than a build. Null values are omitted — Stripe would store the string
     * "null", which reads as a real answer.
     *
     * <p>Well inside Stripe's limit of 50 keys, leaving room for the caller to add what
     * only it knows: the platform fee, the destination account, whether the split
     * happened.
     */
    static Map<String, String> metadata(long bookingId, Map<String, Object> ctx, String kind) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("bookingId", String.valueOf(bookingId));
        if (kind != null && !kind.isBlank()) out.put("kind", kind.toLowerCase());

        // Who is being paid.
        put(out, "businessId", ctx.get("business_id"));
        put(out, "businessName", ctx.get("business_name"));
        put(out, "countryCode", ctx.get("country_code"));
        put(out, "businessCurrency", ctx.get("business_currency"));

        // Who is paying. The email is the one field that links a Stripe payment back to an
        // account without a database lookup, which is why it is here as well as on the
        // customer object.
        put(out, "customerName", ctx.get("client_name"));
        put(out, "customerEmail", ctx.get("client_email"));
        put(out, "customerPhone", ctx.get("client_phone"));
        put(out, "clientId", ctx.get("client_id"));

        // What was bought, and when it happens — the questions a customer disputing a
        // charge actually asks.
        put(out, "serviceId", ctx.get("service_id"));
        put(out, "serviceName", ctx.get("service_name"));
        put(out, "staffId", ctx.get("staff_id"));
        put(out, "staffName", ctx.get("staff_name"));
        put(out, "appointmentDate", ctx.get("appointment_date"));
        put(out, "startTime", ctx.get("start_time"));
        put(out, "endTime", ctx.get("end_time"));
        put(out, "timezone", ctx.get("timezone"));

        // The money as the booking recorded it. A deposit that does not match the price it
        // was calculated from is the single most useful thing to see side by side.
        put(out, "bookingPrice", ctx.get("price"));
        put(out, "depositAmount", ctx.get("deposit_amount"));
        put(out, "depositPaid", ctx.get("deposit_paid"));
        put(out, "bookingStatus", ctx.get("status"));
        put(out, "paymentStatus", ctx.get("payment_status"));
        return out;
    }

    private static void append(StringBuilder out, Object value) {
        String v = str(value);
        if (v != null) out.append(" · ").append(v);
    }

    private static void put(Map<String, String> out, String key, Object value) {
        String v = str(value);
        if (v != null) out.put(key, v.length() <= MAX_VALUE ? v : v.substring(0, MAX_VALUE));
    }

    static String str(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o).trim();
        return v.isEmpty() ? null : v;
    }
}

package com.booksy.booking.service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.PromotionApi;
import com.booksy.payment.api.CommissionApi;
import com.booksy.payment.api.SettlementApi;
import com.booksy.payment.api.StripeConnectApi;

/**
 * #72: the DB side of the Stripe payment flow that used to sit inline in
 * {@code PaymentController} — the checkout-session lookup + currency resolution, and
 * the webhook's {@code stripe_events} dedupe and {@code payment_status} update. The
 * pure Stripe-SDK calls stay in {@link PaymentService}; webhook-signature verification
 * and redirect-URL sanitisation stay in the controller.
 */
@Service
@Slf4j
public class PaymentWebhookService {

    private final JdbcTemplate jdbc;
    private final PaymentRecoveryService paymentRecovery;
    private final PaymentService paymentService;
    private final CommissionApi commissionApi;   // #240
    private final StripeConnectApi stripeConnect;   // #106
    private final PromotionApi promotionApi;   // #128
    private final OnlinePurchaseWebhook onlinePurchases;   // FG-W6-05/06/09
    private final com.booksy.subscription.api.BillingPurchaseApi billingPurchases;   // salon message packs

    // #174: one shared, thread-safe mapper instead of `new ObjectMapper()` per webhook call.
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public PaymentWebhookService(JdbcTemplate jdbc, PaymentService paymentService, CommissionApi commissionApi,
            PaymentRecoveryService paymentRecovery, StripeConnectApi stripeConnect,
            PromotionApi promotionApi, OnlinePurchaseWebhook onlinePurchases,
            com.booksy.subscription.api.BillingPurchaseApi billingPurchases) {
        this.onlinePurchases = onlinePurchases;
        this.billingPurchases = billingPurchases;
        this.paymentRecovery = paymentRecovery;
        this.jdbc = jdbc;
        this.paymentService = paymentService;
        this.commissionApi = commissionApi;
        this.stripeConnect = stripeConnect;
        this.promotionApi = promotionApi;
    }

    /**
     * Build a Stripe Checkout Session for a booking. {@code successUrl}/{@code cancelUrl}
     * are already sanitised by the controller (#39). Returns the legacy
     * {@code {"checkoutUrl": ...}} shape, or the {@code #136} no-payment-required flag.
     */
    public Map<String, String> createCheckout(long bookingId, String safeSuccessUrl, String safeCancelUrl) {
        // Fetch booking price and client email from DB
        Map<String, Object> booking;
        try {
            booking = jdbc.queryForMap(
                "SELECT price, client_email, business_id, payment_status FROM appointments WHERE id = ?", bookingId);
        } catch (Exception ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        // #262: don't open a second checkout for a booking that's already been paid.
        if ("PAID".equals(booking.get("payment_status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking is already paid");
        }
        BigDecimal price = (BigDecimal) booking.get("price");
        String email = (String) booking.get("client_email");
        // #215: use the business's own currency, not a hardcoded "usd".
        String currency = "usd";
        Object bizId = booking.get("business_id");
        Long businessId = bizId instanceof Number n ? n.longValue() : null;
        if (bizId != null) {
            try {
                String c = jdbc.queryForObject(
                    "SELECT currency FROM businesses WHERE id = ?", String.class, bizId);
                if (c != null && !c.isBlank()) currency = c.toLowerCase();   // Stripe wants lowercase ISO
            } catch (Exception ignored) { /* unknown business — fall back to usd */ }
        }
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            return Map.of("checkoutUrl", "no-payment-required", "paymentRequired", "false");  // #136: keep the legacy key, add a flag
        }
        // #163: carry the owning business into the session metadata so the webhook can
        // scope its payment_status update to that tenant.
        String url = paymentService.createCheckoutSession(
                bookingId, businessId, price, currency, safeSuccessUrl, safeCancelUrl, email);
        return Map.of("checkoutUrl", url);
    }

    /**
     * Process a Stripe webhook whose signature the controller has already verified.
     * Returns {@code "duplicate"} or {@code "received"}; throws a 500 (#60) on a
     * processing failure so Stripe redelivers — the {@code @Transactional} rollback
     * also discards the {@code #61} dedupe row so the redelivery re-runs from scratch.
     */
    @Transactional
    public String process(String payload) {
        try {
            // `payload` is the exact byte string Stripe signed and verifyWebhookEvent()
            // just validated — parsing it here is reading verified data, not trusting an
            // unauthenticated caller. (#174: reuse a shared mapper, not a fresh one.)
            JsonNode root = MAPPER.readTree(payload);
            String eventId = root.path("id").asText("");
            String eventType = root.path("type").asText("");
            // Delayed methods (bank debits, vouchers) settle later: Stripe then sends the async_*
            // events instead of a final "completed"/"expired". They mean the same thing to us.
            if ("checkout.session.async_payment_succeeded".equals(eventType)) eventType = "checkout.session.completed";
            if ("checkout.session.async_payment_failed".equals(eventType)) eventType = "checkout.session.expired";

            // #61: Stripe delivers at-least-once — record the event id first and skip if
            // we have already handled it. ON CONFLICT DO NOTHING → 0 rows means duplicate.
            if (!eventId.isBlank()) {
                int inserted = jdbc.update(
                        "INSERT INTO stripe_events (event_id, event_type) VALUES (?, ?) ON CONFLICT (event_id) DO NOTHING",
                        eventId, eventType);
                if (inserted == 0) {
                    log.info("Duplicate Stripe event {} ({}) — already processed", eventId, eventType);
                    return "duplicate";
                }
            }

            // FG-W6-05/06/09: a gift card, wallet top-up or shop order (including a shop session that
            // expired unpaid). Handled and returned on: none of it concerns an appointment.
            if (eventType.startsWith("checkout.session.")
                    && onlinePurchases.handle(eventType, root.path("data").path("object"))) {
                return "received";
            }

            // A salon buying a message pack from booqi (salon billing, not a booking). Idempotent
            // on the subscription side: a redelivery credits nothing twice.
            if (eventType.startsWith("checkout.session.")) {
                JsonNode packObject = root.path("data").path("object");
                String packType = packObject.path("metadata").path("paymentType").asText(null);
                if ("message_pack".equals(packType)) {
                    java.util.Map<String, String> meta = new java.util.HashMap<>();
                    packObject.path("metadata").fields().forEachRemaining(e -> meta.put(e.getKey(), e.getValue().asText()));
                    if ("checkout.session.completed".equals(eventType)) {
                        billingPurchases.onCheckoutCompleted(packType, meta, packObject.path("id").asText(null),
                                packObject.path("payment_intent").asText(null));
                    } else {
                        billingPurchases.onCheckoutExpired(packType, meta, packObject.path("id").asText(null));
                    }
                    return "received";
                }
            }

            if ("checkout.session.completed".equals(eventType)) {
                JsonNode object = root.path("data").path("object");
                JsonNode metadata = object.path("metadata");

                // #128: a salon paying for promoted placement, not a customer paying for a
                // booking. Handled first and returned on, because everything below this
                // point is written for an appointment and there is no appointment here —
                // falling through would log a warning about a booking id that was never
                // meant to exist.
                if ("promotion".equals(metadata.path("paymentType").asText(null))) {
                    String promotionIdStr = metadata.path("promotionId").asText(null);
                    if (promotionIdStr != null) {
                        promotionApi.activatePaidPromotion(Long.parseLong(promotionIdStr),
                                object.path("payment_intent").asText(null));
                    } else {
                        log.warn("Stripe promotion event {} carried no promotionId", eventId);
                    }
                    return "received";
                }

                String bookingIdStr = metadata.path("bookingId").asText(null);
                if (bookingIdStr == null) {
                    bookingIdStr = object.path("client_reference_id").asText(null);
                }
                String businessIdStr = metadata.path("businessId").asText(null);
                // #302: a deposit session only ever collects PART of the price — it must
                // never flip payment_status to the full-payment 'PAID', and must never
                // trigger the #240 sale/commission recording below (that's for the full
                // sale, which hasn't happened yet).
                boolean isDeposit = "deposit".equals(metadata.path("paymentType").asText(null));
                // #238: keep the PaymentIntent so a later refund can target it.
                String paymentIntent = object.path("payment_intent").asText(null);
                // A multi-service visit paid in one session names every appointment.
                java.util.List<Long> payIds = new java.util.ArrayList<>();
                String visitIds = metadata.path("bookingIds").asText("");
                if (!isDeposit && !visitIds.isBlank()) {
                    for (String part : visitIds.split(",")) {
                        if (!part.isBlank()) payIds.add(Long.parseLong(part.trim()));
                    }
                } else if (bookingIdStr != null && !bookingIdStr.isEmpty()) {
                    payIds.add(Long.parseLong(bookingIdStr));
                }
                for (long bookingId : payIds) {
                    Long businessId = (businessIdStr != null && !businessIdStr.isEmpty())
                            ? Long.parseLong(businessIdStr) : null;
                    // #163: scope the update to the business named in the session metadata
                    // (which we set when creating the session). A valid Stripe event can
                    // still only be trusted as far as its own metadata; matching both keys
                    // keeps a session that names booking X from flipping a different
                    // tenant's row if the ids were ever reused. Sessions created before
                    // #163 have no businessId — fall back to id-only for those.
                    // #111: paying the deposit is what confirms the booking. It is held at
                    // PENDING from creation until the money lands, so without this line the
                    // customer pays and the slot is still cancelled minutes later by
                    // DepositEnforcementService. Only PENDING is promoted — a booking the
                    // salon has since completed or cancelled must not be dragged back.
                    String confirmOnDeposit =
                            "status = CASE WHEN status = 'PENDING' THEN 'CONFIRMED' ELSE status END, ";
                    // Paying the full price online also covers a deposit the salon asked
                    // for: the booking is no longer waiting on it.
                    String settlesDeposit = "deposit_paid = CASE WHEN deposit_amount > 0 THEN true "
                            + "ELSE deposit_paid END, status = CASE WHEN status = 'PENDING' "
                            + "AND deposit_amount > 0 THEN 'CONFIRMED' ELSE status END, ";
                    int rows = isDeposit
                            ? (businessId != null
                                    ? jdbc.update("UPDATE appointments SET deposit_paid = true, "
                                            + confirmOnDeposit
                                            + "payment_status = 'PENDING', updated_at = NOW() "
                                            + "WHERE id = ? AND business_id = ?", bookingId, businessId)
                                    : jdbc.update("UPDATE appointments SET deposit_paid = true, "
                                            + confirmOnDeposit
                                            + "payment_status = 'PENDING', updated_at = NOW() WHERE id = ?", bookingId))
                            : (businessId != null
                                    ? jdbc.update("UPDATE appointments SET payment_status = 'PAID', " + settlesDeposit
                                            + "stripe_payment_intent = COALESCE(?, stripe_payment_intent), "
                                            + "updated_at = NOW() WHERE id = ? AND business_id = ?",
                                            paymentIntent, bookingId, businessId)
                                    : jdbc.update("UPDATE appointments SET payment_status = 'PAID', " + settlesDeposit
                                            + "stripe_payment_intent = COALESCE(?, stripe_payment_intent), "
                                            + "updated_at = NOW() WHERE id = ?", paymentIntent, bookingId));
                    if (rows == 0) {
                        // Unknown booking (or business mismatch) — nothing we can do; don't
                        // make Stripe retry forever.
                        log.warn("Stripe webhook {} references unknown booking {} (business {})",
                                eventId, bookingId, businessIdStr);
                    } else if (isDeposit) {
                        log.info("Marked booking {} deposit as PAID via Stripe webhook {}", bookingId, eventId);
                        // FG-W6-02: keep the deposit's PaymentIntent so a late-cancellation fee can be
                        // kept out of it and the rest refunded. Only when it is not already set.
                        if (paymentIntent != null && !paymentIntent.isBlank()) {
                            jdbc.update("UPDATE appointments SET stripe_payment_intent = ? WHERE id = ? "
                                    + "AND (stripe_payment_intent IS NULL OR stripe_payment_intent = '')",
                                    paymentIntent, bookingId);
                        }
                        // The deposit went to booqi: booqi owes it to the salon, minus commission.
                        bookOnlinePayable(bookingId, paymentIntent, true);
                    } else {
                        log.info("Marked booking {} as PAID via Stripe webhook {}", bookingId, eventId);
                        // A booking that had a declined card and has now paid is no longer
                        // waiting on anything — close the hold before it can expire and
                        // cancel a booking that is paid for.
                        paymentRecovery.markRecovered(bookingId);
                        // #240: marking payment_status=PAID here used to be the ONLY effect —
                        // POS/manual confirmation (PaymentConfirmationService) always creates a
                        // `sales` row (+ commissions), but this webhook never did, so a Stripe-
                        // paid appointment's revenue was invisible in the Sales dashboard and
                        // undercounted in Analytics (which reads `sales`), and no commission was
                        // ever recorded for it. Record the same sale a POS confirmation would —
                        // but never let a failure here roll back the payment_status update above:
                        // Stripe already collected the money, so losing that confirmation because
                        // a downstream reporting/commission side-effect failed would be worse
                        // than the original bug.
                        try {
                            recordSaleForStripePayment(bookingId);
                        } catch (Exception e) {
                            log.error("Failed to record sale for Stripe-paid booking {} (payment_status "
                                    + "is still correctly PAID) — Sales/Analytics/commissions will miss it "
                                    + "until reconciled", bookingId, e);
                        }
                        // The payment went to booqi: booqi owes it to the salon, minus commission. Not
                        // wrapped in a catch on purpose: a failed statement poisons this transaction
                        // anyway, and a 500 makes Stripe redeliver so the payable is never lost.
                        bookOnlinePayable(bookingId, paymentIntent, false);
                    }
                }
            }
            // FG-W6-04: a payment link's checkout finished. The booking itself was settled by the
            // branch above (it rides on the same bookingId metadata); this only closes the link.
            if ("checkout.session.completed".equals(eventType)) {
                String linkId = root.path("data").path("object").path("metadata").path("paymentLinkId").asText("");
                if (!linkId.isBlank()) {
                    try {
                        jdbc.update("UPDATE payment_links SET status = 'PAID', paid_at = NOW() "
                                + "WHERE public_id = ?::uuid AND status <> 'PAID'", linkId);
                    } catch (Exception e) {
                        log.warn("Stripe event {} named a bad payment link id", eventId);
                    }
                }
            }
            // A declined card, or a checkout the customer walked away from. Both used to
            // land here and be ignored, which is why a failed payment silently ended the
            // booking: nothing held the slot and nothing told anybody.
            if ("payment_intent.payment_failed".equals(eventType)
                    || "charge.failed".equals(eventType)
                    || "checkout.session.expired".equals(eventType)) {
                JsonNode object = root.path("data").path("object");
                Long bookingId = bookingIdOf(object);
                if (bookingId != null) {
                    JsonNode error = object.path("last_payment_error");
                    String code = error.path("code").asText(
                            "checkout.session.expired".equals(eventType) ? "session_expired" : "card_declined");
                    String message = error.path("message").asText(null);
                    paymentRecovery.recordFailure(bookingId, code, message);
                } else {
                    log.warn("Stripe {} event {} carried no bookingId", eventType, eventId);
                }
            }

            // #106: a salon finished (or lost) Stripe onboarding. The panel refreshes this
            // itself when the salon lands back on it, but that only covers a salon still
            // sitting at the screen — Stripe can clear an account hours later, after it
            // has reviewed a document, and until this lands every booking for that salon
            // pays onto the platform account instead of theirs.
            if ("account.updated".equals(eventType)) {
                JsonNode account = root.path("data").path("object");
                String accountId = account.path("id").asText(null);
                if (accountId != null) {
                    stripeConnect.applyAccountCapabilities(accountId,
                            account.path("charges_enabled").asBoolean(false),
                            account.path("payouts_enabled").asBoolean(false));
                } else {
                    log.warn("Stripe account.updated event {} carried no account id", eventId);
                }
            }

            // "received" only after the DB work has committed.
            return "received";
        } catch (Exception ex) {
            // #60: let it propagate as a 500 (via GlobalExceptionHandler) so Stripe
            // redelivers instead of permanently losing the payment status. Because it
            // escapes the @Transactional method, the dedupe row is rolled back too, so
            // the redelivery re-runs from scratch.
            log.error("Error processing Stripe webhook {} — will 500 for redelivery", safeEventId(payload), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Webhook processing failed");
        }
    }

    private SettlementApi settlementApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSettlementApi(SettlementApi settlementApi) {
        this.settlementApi = settlementApi;
    }

    /**
     * Books what booqi now owes the salon for an online payment it just collected (the webhook is
     * the only caller, so only a Stripe-confirmed payment ever creates a payable). Keyed on the
     * PaymentIntent and the booking, so a replayed event books nothing twice. Pay-at-salon
     * bookings never get here.
     */
    private void bookOnlinePayable(long bookingId, String paymentIntent, boolean deposit) {
        if (settlementApi == null) return;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT business_id, price, deposit_amount FROM appointments WHERE id = ?", bookingId);
        if (rows.isEmpty() || rows.get(0).get("business_id") == null) return;
        Map<String, Object> a = rows.get(0);
        Object amount = deposit ? a.get("deposit_amount") : a.get("price");
        if (!(amount instanceof BigDecimal gross) || gross.signum() <= 0) return;
        List<Long> sale = jdbc.queryForList("SELECT id FROM sales WHERE appointment_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, bookingId);
        String ref = (deposit ? "dep:" : "pay:") + (paymentIntent == null || paymentIntent.isBlank() ? "appt" : paymentIntent)
                + ":" + bookingId;
        settlementApi.recordOnlinePayment(((Number) a.get("business_id")).longValue(),
                deposit || sale.isEmpty() ? null : sale.get(0), paymentIntent, ref, gross);
    }

    /**
     * The booking a Stripe object belongs to. A PaymentIntent carries the metadata we set
     * on the session; a Session carries it directly, and older ones only have
     * client_reference_id.
     */
    private static Long bookingIdOf(JsonNode object) {
        JsonNode metadata = object.path("metadata");
        String value = metadata.path("bookingId").asText(null);
        if (value == null || value.isBlank()) {
            value = object.path("client_reference_id").asText(null);
        }
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * #240: mirrors what {@code PaymentConfirmationService.confirmPayment} does for a
     * POS/manual sale — inserts a {@code sales} row (+ one {@code sale_items} line) for
     * the appointment and records its commission — so a Stripe-paid appointment shows
     * up in Sales/Analytics/commissions the same way a POS-confirmed one does.
     *
     * <p>Idempotent on {@code appointment_id}: Stripe delivers at-least-once, and while
     * {@code stripe_events}' dedupe already skips a truly duplicate event, this is a
     * second, cheap guard against ever double-recording the same appointment's sale.
     */
    void recordSaleForStripePayment(long appointmentId) {
        boolean alreadyRecorded = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM sales WHERE appointment_id = ?)", Boolean.class, appointmentId));
        if (alreadyRecorded) {
            log.info("Stripe-paid booking {} already has a sale recorded — skipping", appointmentId);
            return;
        }

        Map<String, Object> appt;
        try {
            appt = jdbc.queryForMap(
                    "SELECT business_id, staff_id, service_id, service_name, price, "
                    + "client_id, client_name, client_phone, client_email "
                    + "FROM appointments WHERE id = ?", appointmentId);
        } catch (Exception e) {
            log.warn("Stripe-paid booking {} vanished before its sale could be recorded", appointmentId);
            return;
        }

        BigDecimal price = appt.get("price") instanceof BigDecimal bd ? bd : BigDecimal.ZERO;
        Long businessId = toLong(appt.get("business_id"));
        Long staffId = toLong(appt.get("staff_id"));
        if (businessId == null) return;

        LocalDateTime now = LocalDateTime.now();
        Long saleId = jdbc.queryForObject(
                "INSERT INTO sales (business_id, staff_id, client_id, client_name, client_phone, client_email, "
                + "sale_date, sale_time, subtotal, total, payment_method, status, notes, bill_number, bill_id, "
                + "appointment_id, created_at, updated_at) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,'CARD','COMPLETED',?,?,?,?,?,?) RETURNING id",
                Long.class,
                businessId, staffId, toLong(appt.get("client_id")),
                appt.get("client_name"), appt.get("client_phone"), appt.get("client_email"),
                java.sql.Date.valueOf(LocalDate.now()), java.sql.Time.valueOf(LocalTime.now()),
                price, price, "Stripe checkout payment", "BILL-" + System.currentTimeMillis(),
                UUID.randomUUID().toString(), appointmentId, Timestamp.valueOf(now), Timestamp.valueOf(now));

        jdbc.update(
                "INSERT INTO sale_items (sale_id, service_id, service_name, service_type, quantity, unit_price, total_price) "
                + "VALUES (?,?,?,'SERVICE',1,?,?)",
                saleId, toLong(appt.get("service_id")), appt.get("service_name"), price, price);

        try {
            commissionApi.recordSaleCommissions(businessId, saleId, appointmentId,
                    List.of(new CommissionApi.SaleLine(staffId, toLong(appt.get("service_id")), null, price)));
        } catch (Exception e) {
            log.warn("Commission recording failed for Stripe-paid sale {}: {}", saleId, e.toString());
        }
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        try { return Long.parseLong(v.toString()); } catch (NumberFormatException e) { return null; }
    }

    private static String safeEventId(String payload) {
        try {
            return MAPPER.readTree(payload).path("id").asText("");
        } catch (Exception e) {
            return "?";
        }
    }
}

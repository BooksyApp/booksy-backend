package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.stripe.exception.StripeException;
import com.stripe.model.Customer;
import com.stripe.model.PaymentIntent;
import com.stripe.model.PaymentMethod;
import com.stripe.model.SetupIntent;
import com.stripe.model.StripeError;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.CustomerUpdateParams;
import com.stripe.param.PaymentIntentCreateParams;
import com.stripe.param.SetupIntentCreateParams;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * A card the customer does not have to type in again.
 *
 * <p>Every deposit was a fresh Checkout session, including for somebody who had paid the
 * same way four times. On a phone, re-entering a card is the most annoying thing the app
 * asks anybody to do, and it sits at the exact moment the customer has already decided to
 * book.
 *
 * <p>No card number touches this database. Stripe holds the card and gives back two
 * opaque ids, which is all that is stored — the brand and last four digits are kept only
 * so the app can say "Visa ending 4242" instead of showing nothing.
 */
@Service
@Slf4j
public class SavedCardService {

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final PaymentSplitService splits;

    public SavedCardService(JdbcTemplate jdbc, PaymentService payments, PaymentSplitService splits) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.splits = splits;
    }

    /**
     * Whether this customer has a card on file at all.
     *
     * <p>Exists so the deposit path can ask before charging: {@link #chargeSaved} answers
     * "no card" with a 404, and a booking flow that has to catch an exception to discover
     * the ordinary case reads as though something went wrong.
     */
    public boolean hasSavedCard(String email) {
        try {
            return count(userId(email)) > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** The cards this customer has saved. */
    public List<Map<String, Object>> list(String email) {
        long userId = userId(email);
        return jdbc.queryForList(
                "SELECT id, brand, last4, exp_month, exp_year, is_default, created_at "
                + "FROM customer_payment_methods WHERE user_id = ? ORDER BY is_default DESC, id DESC", userId);
    }

    /**
     * Start saving one. The app takes the returned client secret into Stripe's own card
     * sheet, so the card details go from the phone to Stripe without passing through here.
     */
    public Map<String, Object> beginSetup(String email) {
        long userId = userId(email);
        if (!payments.isStripeEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Card payments are not switched on for this deployment");
        }
        String customerId = stripeCustomerId(userId, email);
        try {
            SetupIntent intent = SetupIntent.create(SetupIntentCreateParams.builder()
                    .setCustomer(customerId)
                    .setUsage(SetupIntentCreateParams.Usage.OFF_SESSION)
                    // #109: cards only. Left unset, Stripe offers every method enabled on
                    // the account — BLIK, Klarna, bank debits — and the sheet becomes a
                    // list to choose from instead of the card form the customer asked for.
                    //
                    // It also has to be true, not just tidy: this card is saved to be
                    // charged later without the customer present, and most of those methods
                    // cannot be. Offering one here would save something that fails at the
                    // first deposit.
                    .addPaymentMethodType("card")
                    .build());
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("clientSecret", intent.getClientSecret());
            out.put("customerId", customerId);
            return out;
        } catch (StripeException e) {
            log.error("Could not start card setup for user {}: {}", userId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error: " + e.getMessage());
        }
    }

    /**
     * FG-W6-03 (web): save a card through Stripe-hosted Checkout in setup mode, so the card
     * number never touches booqi or the page. Returns the Checkout URL. Redirect URLs are
     * validated by the controller.
     */
    public Map<String, Object> beginHostedSetup(String email, String successUrl, String cancelUrl) {
        long userId = userId(email);
        if (!payments.isStripeEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Card payments are not switched on for this deployment");
        }
        String customerId = stripeCustomerId(userId, email);
        try {
            com.stripe.model.checkout.Session session = com.stripe.model.checkout.Session.create(
                    com.stripe.param.checkout.SessionCreateParams.builder()
                            .setMode(com.stripe.param.checkout.SessionCreateParams.Mode.SETUP)
                            .setCustomer(customerId)
                            .addPaymentMethodType(com.stripe.param.checkout.SessionCreateParams.PaymentMethodType.CARD)
                            .setSuccessUrl(successUrl + (successUrl.contains("?") ? "&" : "?")
                                    + "setup_session={CHECKOUT_SESSION_ID}")
                            .setCancelUrl(cancelUrl)
                            .putMetadata("userId", String.valueOf(userId))
                            .putMetadata("paymentType", "card_setup")
                            .build());
            return Map.of("url", session.getUrl());
        } catch (StripeException e) {
            log.error("Could not start hosted card setup for user {}: {}", userId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error: " + e.getMessage());
        }
    }

    /**
     * Finish a hosted setup: read the finished session back from Stripe (never trust the
     * client), check it belongs to this caller's Stripe customer, and save the card it made.
     */
    @Transactional
    public Map<String, Object> finishHostedSetup(String email, String sessionId) {
        long userId = userId(email);
        if (sessionId == null || !sessionId.startsWith("cs_")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No setup session given");
        }
        if (!payments.isStripeEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Card payments are not switched on");
        }
        String customerId = stripeCustomerId(userId, email);
        try {
            com.stripe.model.checkout.Session session = com.stripe.model.checkout.Session.retrieve(
                    sessionId, com.stripe.param.checkout.SessionRetrieveParams.builder()
                            .addExpand("setup_intent").build(), null);
            if (!customerId.equals(session.getCustomer()) || !"complete".equals(session.getStatus())
                    || session.getSetupIntentObject() == null
                    || session.getSetupIntentObject().getPaymentMethod() == null) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "That setup session is not yours or not finished");
            }
            return confirmSetup(email, session.getSetupIntentObject().getPaymentMethod(), false);
        } catch (StripeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error: " + e.getMessage());
        }
    }

    /**
     * Finish saving one, after the app's card sheet succeeds. The brand and last four are
     * read back from Stripe rather than taken from the client, so a caller cannot label
     * somebody else's card as their own.
     */
    @Transactional
    public Map<String, Object> confirmSetup(String email, String paymentMethodId, boolean makeDefault) {
        long userId = userId(email);
        if (paymentMethodId == null || paymentMethodId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No payment method given");
        }
        String customerId = stripeCustomerId(userId, email);

        String brand = null;
        String last4 = null;
        Long expMonth = null;
        Long expYear = null;
        if (payments.isStripeEnabled()) {
            try {
                PaymentMethod method = PaymentMethod.retrieve(paymentMethodId);
                if (method.getCustomer() != null && !method.getCustomer().equals(customerId)) {
                    // The method belongs to somebody else's Stripe customer. Saving it would
                    // let one account charge another's card.
                    throw new ResponseStatusException(HttpStatus.FORBIDDEN, "That card is not yours to save");
                }
                if (method.getCustomer() == null) {
                    method.attach(Map.of("customer", customerId));
                }
                if (method.getCard() != null) {
                    brand = method.getCard().getBrand();
                    last4 = method.getCard().getLast4();
                    expMonth = method.getCard().getExpMonth();
                    expYear = method.getCard().getExpYear();
                }
            } catch (StripeException e) {
                log.error("Could not read payment method {}: {}", paymentMethodId, e.getMessage());
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error: " + e.getMessage());
            }
        }

        boolean first = count(userId) == 0;
        boolean isDefault = makeDefault || first;
        if (isDefault) {
            jdbc.update("UPDATE customer_payment_methods SET is_default = FALSE WHERE user_id = ?", userId);
        }
        jdbc.update(
                "INSERT INTO customer_payment_methods (user_id, stripe_customer_id, stripe_method_id, brand, last4, "
                + "exp_month, exp_year, is_default) VALUES (?,?,?,?,?,?,?,?) "
                + "ON CONFLICT (stripe_method_id) DO UPDATE SET is_default = EXCLUDED.is_default",
                userId, customerId, paymentMethodId, brand, last4,
                expMonth != null ? expMonth.intValue() : null,
                expYear != null ? expYear.intValue() : null, isDefault);

        // #109: a card saved as the default has to be the default at Stripe too, not just
        // in this table — otherwise the very first card a customer saves is default here
        // and nothing there.
        if (isDefault) syncDefaultToStripe(customerId, paymentMethodId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("brand", brand);
        out.put("last4", last4);
        out.put("isDefault", isDefault);
        return out;
    }

    @Transactional
    public void forget(String email, long methodId) {
        long userId = userId(email);
        String stripeId = jdbc.query(
                "SELECT stripe_method_id FROM customer_payment_methods WHERE id = ? AND user_id = ?",
                rs -> rs.next() ? rs.getString(1) : null, methodId, userId);
        if (stripeId == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such card");
        }
        jdbc.update("DELETE FROM customer_payment_methods WHERE id = ? AND user_id = ?", methodId, userId);
        // Detaching at Stripe is best-effort: the row is gone either way, and a card left
        // attached there is invisible to this customer.
        if (payments.isStripeEnabled()) {
            try {
                PaymentMethod.retrieve(stripeId).detach();
            } catch (StripeException e) {
                log.warn("Could not detach payment method {}: {}", stripeId, e.getMessage());
            }
        }
        // Never leave an account with cards but no default.
        Integer remaining = jdbc.queryForObject(
                "SELECT COUNT(*) FROM customer_payment_methods WHERE user_id = ? AND is_default", Integer.class, userId);
        if (remaining != null && remaining == 0) {
            jdbc.update("UPDATE customer_payment_methods SET is_default = TRUE WHERE id = ("
                    + "SELECT id FROM customer_payment_methods WHERE user_id = ? ORDER BY id DESC LIMIT 1)", userId);
        }
    }

    @Transactional
    public void makeDefault(String email, long methodId) {
        long userId = userId(email);
        int rows = jdbc.update(
                "UPDATE customer_payment_methods SET is_default = FALSE WHERE user_id = ?", userId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No cards saved");
        }
        int set = jdbc.update(
                "UPDATE customer_payment_methods SET is_default = TRUE WHERE id = ? AND user_id = ?", methodId, userId);
        if (set == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such card");
        }
        // #109: tell Stripe too, so the two do not disagree about which card is the default.
        Map<String, Object> card = jdbc.queryForMap(
                "SELECT stripe_customer_id, stripe_method_id FROM customer_payment_methods WHERE id = ?", methodId);
        syncDefaultToStripe((String) card.get("stripe_customer_id"), (String) card.get("stripe_method_id"));
    }

    /**
     * Charge the saved card without the customer present — what makes the whole thing
     * worth having, because it turns a deposit from a checkout page into one tap.
     *
     * <p>Returns whether it went through. A card that needs the bank's approval comes back
     * needing action, and the caller falls back to a full checkout rather than pretending
     * the money moved.
     */
    public Map<String, Object> chargeSaved(String email, long bookingId, BigDecimal amount, String currency) {
        return chargeSaved(email, bookingId, amount, currency, "Deposit", null);
    }

    /**
     * FG-W6-02: the same off-session charge for another purpose (a late-cancellation fee).
     * {@code idempotencyKey} makes a repeated call reuse the first PaymentIntent.
     */
    public Map<String, Object> chargeSaved(String email, long bookingId, BigDecimal amount, String currency,
                                           String kind, String idempotencyKey) {
        long userId = userId(email);
        Map<String, Object> card;
        try {
            card = jdbc.queryForMap(
                    "SELECT stripe_customer_id, stripe_method_id FROM customer_payment_methods "
                    + "WHERE user_id = ? ORDER BY is_default DESC, id DESC LIMIT 1", userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No card saved");
        }

        Map<String, Object> out = new LinkedHashMap<>();
        if (!payments.isStripeEnabled()) {
            out.put("status", "unavailable");
            return out;
        }

        // #106: where the money goes and what booqi keeps. The currency argument is now
        // only a hint — the salon's country decides, because a caller guessing "pln" for a
        // London salon produced a charge in the wrong money that still succeeded.
        Map<String, Object> ctx = BookingChargeLabel.context(jdbc, bookingId);
        Long businessId = ctx.get("business_id") == null ? null
                : ((Number) ctx.get("business_id")).longValue();
        PaymentSplitService.Split split = splits.resolve(businessId, amount);
        if (currency != null && !currency.equalsIgnoreCase(split.currency())) {
            log.warn("Booking {} was charged in {} (the salon's country), not the requested {}",
                    bookingId, split.currency(), currency);
        }

        try {
            PaymentIntentCreateParams.Builder params = PaymentIntentCreateParams.builder()
                    .setAmount(PaymentService.toCents(amount))
                    .setCurrency(split.currency().toLowerCase())
                    .setCustomer((String) card.get("stripe_customer_id"))
                    .setPaymentMethod((String) card.get("stripe_method_id"))
                    .setOffSession(true)
                    .setConfirm(true)
                    // #109: a sentence, not an id. This is the column the Stripe dashboard
                    // shows and the one a payout report is read against.
                    .setDescription(BookingChargeLabel.describe(bookingId, ctx, kind));

            // Everything the booking knows, so a payment that goes wrong can be understood
            // from the Stripe dashboard alone rather than by going back to the database for
            // a booking that may since have been cancelled or edited.
            params.putAllMetadata(BookingChargeLabel.metadata(bookingId, ctx, kind.toLowerCase()));

            // Stripe emails the receipt itself, which is one fewer thing for booqi to send
            // and get wrong. In test mode Stripe delivers nothing, so this is safe to set
            // before going live.
            String receiptEmail = BookingChargeLabel.str(ctx.get("client_email"));
            if (receiptEmail == null) receiptEmail = email;
            if (receiptEmail != null && !receiptEmail.isBlank()) params.setReceiptEmail(receiptEmail);

            // What the split actually did, recorded on the payment rather than inferred
            // later. "The salon says they were paid the wrong amount" is answered by these
            // three lines and nothing else.
            params.putMetadata("platformFee", String.valueOf(split.feeCents()));
            params.putMetadata("settlementCurrency", split.currency());
            params.putMetadata("payoutRouted", String.valueOf(!split.platformOnly()));
            if (split.destination() != null) params.putMetadata("destinationAccount", split.destination());

            if (split.destination() != null) {
                // A destination charge: the payment is made on the platform account and
                // Stripe moves the salon's share across in the same operation. Stripe's own
                // fee comes off the platform, not the salon — that is what lets the salon be
                // quoted one all-in rate it can predict.
                params.setTransferData(PaymentIntentCreateParams.TransferData.builder()
                        .setDestination(split.destination())
                        .build());
                if (split.feeCents() > 0) params.setApplicationFeeAmount(split.feeCents());
            }

            PaymentIntent intent = idempotencyKey == null ? PaymentIntent.create(params.build())
                    : PaymentIntent.create(params.build(), com.stripe.net.RequestOptions.builder()
                            .setIdempotencyKey(idempotencyKey).build());
            out.put("status", intent.getStatus());
            out.put("paid", "succeeded".equals(intent.getStatus()));
            out.put("paymentIntentId", intent.getId());
            out.put("currency", split.currency());
            // The caller cannot see the split, but reconciliation has to: this is the flag
            // that says the salon's share is sitting on the platform account awaiting a
            // manual transfer because it had not finished onboarding.
            out.put("platformOnly", split.platformOnly());
            return out;
        } catch (StripeException e) {
            // Not a 502: a declined card is a normal outcome, and the caller's answer to it
            // is to offer a checkout page, not to fail the request.
            log.info("Off-session charge for booking {} did not go through: {}", bookingId, e.getMessage());
            out.put("status", "failed");
            out.put("paid", false);
            out.put("message", e.getMessage());

            // The one failure that is not a failure. Under PSD2 a bank may insist the
            // customer authenticates even for a card they have already approved for
            // off-session use; Stripe hands back the intent it got that answer on, and
            // confirming it on-session in the app rescues the payment. Dropping the
            // client secret here — as this did before — turned a recoverable 3-D Secure
            // prompt into a lost booking.
            StripeError error = e.getStripeError();
            if (error != null && "authentication_required".equals(error.getCode())) {
                PaymentIntent pending = error.getPaymentIntent();
                out.put("status", "authentication_required");
                out.put("requiresAction", true);
                if (pending != null) {
                    out.put("paymentIntentId", pending.getId());
                    out.put("clientSecret", pending.getClientSecret());
                }
            }
            return out;
        }
    }

    // ------------------------------------------------------------------

    private int count(long userId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM customer_payment_methods WHERE user_id = ?", Integer.class, userId);
        return n != null ? n : 0;
    }

    /** One Stripe customer per account, created the first time a card is saved. */
    private String stripeCustomerId(long userId, String email) {
        // #108: users first, because this has to answer before any card exists. It used to
        // read only customer_payment_methods — which is empty until a card is saved — so
        // beginSetup minted a customer, dropped it, and confirmSetup minted a second one.
        // The card then belonged to the first and was rejected as "not yours to save",
        // which made saving a FIRST card impossible for every account.
        String stored = jdbc.query(
                "SELECT stripe_customer_id FROM users WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, userId);
        if (stored != null && !stored.isBlank()) {
            return stored;
        }
        // Anyone who saved a card before the column existed. The migration backfills these,
        // but a row written between the migration and this deploy would still land here.
        String fromCards = jdbc.query(
                "SELECT stripe_customer_id FROM customer_payment_methods WHERE user_id = ? LIMIT 1",
                rs -> rs.next() ? rs.getString(1) : null, userId);
        if (fromCards != null && !fromCards.isBlank()) {
            remember(userId, fromCards);
            return fromCards;
        }
        if (!payments.isStripeEnabled()) {
            // Not persisted: a placeholder from a deployment with no Stripe must not become
            // the id a real one later trusts.
            return "mock-customer-" + userId;
        }
        try {
            // #109: name and phone as well as the email. Stripe's dashboard showed a wall of
            // anonymous customers identified only by an address, which is no use to anybody
            // reconciling a payment or answering "who is this charge from".
            Map<String, Object> who = profile(userId);
            CustomerCreateParams.Builder params = CustomerCreateParams.builder()
                    .setEmail(email)
                    .putMetadata("userId", String.valueOf(userId))
                    .putMetadata("source", "booqi-customer-app");
            String name = fullName(who);
            if (name == null) name = nameFromBookings(email);
            if (name != null) params.setName(name);
            String phone = str(who.get("phone"));
            if (phone != null) params.setPhone(phone);

            // The line Stripe shows under the customer's name in its own list. Without it
            // the list is a column of email addresses.
            final String customerLabel = name;
            params.setDescription("booqi customer"
                    + (customerLabel != null ? " · " + customerLabel : "") + " · #" + userId);
            String created = str(who.get("created_at"));
            if (created != null) params.putMetadata("accountCreatedAt", created);
            String role = str(who.get("role"));
            if (role != null) params.putMetadata("role", role);

            Customer customer = Customer.create(params.build());
            remember(userId, customer.getId());
            return customer.getId();
        } catch (StripeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error: " + e.getMessage());
        }
    }

    /** Name and phone for the Stripe customer. Never throws: a missing name is not fatal. */
    private Map<String, Object> profile(long userId) {
        try {
            return jdbc.queryForMap("SELECT first_name, last_name, phone, role, created_at FROM users WHERE id = ?", userId);
        } catch (Exception e) {
            return Map.of();
        }
    }

    /**
     * The name the customer last gave a salon.
     *
     * <p>Stripe shows a customer's email wherever it has no name, which is how a dashboard
     * ends up being a column of addresses. {@code users.first_name} is the right source and
     * it is empty for anyone who signed up through a route that never asked — so the name
     * typed onto a booking is the fallback, because it is a real name a person chose to
     * give rather than something inferred from an address.
     */
    private String nameFromBookings(String email) {
        if (email == null || email.isBlank()) return null;
        try {
            return jdbc.query(
                    "SELECT client_name FROM appointments WHERE LOWER(client_email) = LOWER(?) "
                    + "AND client_name IS NOT NULL AND client_name <> '' ORDER BY id DESC LIMIT 1",
                    rs -> rs.next() ? rs.getString(1) : null, email);
        } catch (Exception e) {
            return null;
        }
    }

    private static String fullName(Map<String, Object> who) {
        String first = str(who.get("first_name"));
        String last = str(who.get("last_name"));
        if (first == null && last == null) return null;
        return (first == null ? "" : first) + (first != null && last != null ? " " : "") + (last == null ? "" : last);
    }

    private static String str(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o).trim();
        return v.isEmpty() ? null : v;
    }

    /**
     * Point the Stripe customer at the card this app calls the default.
     *
     * <p>Without this the two disagree: the app shows one card as default and Stripe, which
     * is what actually gets charged when no payment method is named, keeps whatever it had.
     * Off-session charges name the card explicitly so they were never wrong — but anything
     * Stripe initiates on its own, and the dashboard, both read this field.
     *
     * <p>Best-effort. The default is recorded locally either way, and failing the request
     * would mean a customer cannot pick a card because Stripe is briefly unreachable.
     */
    private void syncDefaultToStripe(String customerId, String paymentMethodId) {
        if (!payments.isStripeEnabled() || customerId == null || customerId.startsWith("mock-")) return;
        if (paymentMethodId == null || paymentMethodId.isBlank()) return;
        try {
            Customer.retrieve(customerId).update(CustomerUpdateParams.builder()
                    .setInvoiceSettings(CustomerUpdateParams.InvoiceSettings.builder()
                            .setDefaultPaymentMethod(paymentMethodId)
                            .build())
                    .build());
        } catch (StripeException e) {
            log.warn("Could not set the default payment method on Stripe customer {}: {}",
                    customerId, e.getMessage());
        }
    }

    /**
     * Store the Stripe customer against the user, once.
     *
     * <p>The write is conditional so two requests racing to save a first card cannot
     * overwrite each other: whichever loses keeps the winner's id rather than pointing the
     * account at an orphaned customer. Best-effort — failing to record it must not fail the
     * card the customer is in the middle of saving, and the next call mints a fresh one.
     */
    private void remember(long userId, String customerId) {
        try {
            jdbc.update(
                    "UPDATE users SET stripe_customer_id = ? WHERE id = ? AND stripe_customer_id IS NULL",
                    customerId, userId);
        } catch (Exception e) {
            log.warn("Could not store the Stripe customer for user {}: {}", userId, e.getMessage());
        }
    }

    private long userId(String email) {
        Long id = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, email);
        if (id == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unknown account");
        }
        return id;
    }
}

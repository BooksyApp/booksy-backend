package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.StoredValueApi;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.web.RedirectUrlValidator;

/**
 * FG-W6-05: gift cards sold on the salon page. The customer picks an amount (a preset or their own,
 * between the salon's minimum and maximum) and names a recipient; Stripe Checkout takes the money.
 * The card is created only by the verified webhook, once per order, through the same gift-card code
 * the till uses, and the code is emailed to the recipient in the language the buyer chose.
 */
@Service
@Slf4j
public class GiftCardSaleService {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Set<String> LOCALES = Set.of("az", "en", "ru");

    public record Request(BigDecimal amount, String recipientName, String recipientEmail, String message,
                          String locale, String successUrl, String cancelUrl) {}

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final OnlineSalesSettingsService settings;
    private final RedirectUrlValidator redirects;
    private final StoredValueApi storedValue;
    private final PlatformMessageApi messages;


    private com.booksy.payment.api.SettlementApi settlementApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSettlementApi(com.booksy.payment.api.SettlementApi settlementApi) {
        this.settlementApi = settlementApi;
    }

    public GiftCardSaleService(JdbcTemplate jdbc, PaymentService payments, OnlineSalesSettingsService settings,
                               RedirectUrlValidator redirects, StoredValueApi storedValue, PlatformMessageApi messages) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.settings = settings;
        this.redirects = redirects;
        this.storedValue = storedValue;
        this.messages = messages;
    }

    /** Opens Checkout for a gift card. The signed-in customer is the buyer; the amount is held to the salon's range. */
    @Transactional
    public Map<String, String> startCheckout(String buyerEmail, long businessId, Request r) {
        payments.requireOnlinePaymentsLive();
        if (!payments.isOnlineEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Online payments are not switched on");
        }
        OnlineSalesSettingsService.Settings s = settings.get(businessId);
        if (!s.giftCardsEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This salon does not sell gift cards online");
        }
        if (r == null || r.amount() == null) throw bad("Amount is required");
        BigDecimal amount = OnlineSalesSettingsService.money(r.amount());
        if (amount.compareTo(s.giftCardMin()) < 0 || amount.compareTo(s.giftCardMax()) > 0) {
            throw bad("The amount must be between " + s.giftCardMin() + " and " + s.giftCardMax());
        }
        String name = clean(r.recipientName(), 120);
        String to = clean(r.recipientEmail(), 255);
        if (name == null) throw bad("Recipient name is required");
        if (to == null || !EMAIL.matcher(to).matches()) throw bad("A valid recipient email is required");
        String message = clean(r.message(), 500);
        String locale = r.locale() == null ? null : r.locale().trim().toLowerCase();
        if (locale != null && !LOCALES.contains(locale)) locale = null;
        String currency = settings.currencyOf(businessId);
        String buyerName = jdbc.queryForList("SELECT NULLIF(TRIM(COALESCE(first_name,'') || ' ' || COALESCE(last_name,'')), '') "
                + "FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", String.class, buyerEmail).stream().findFirst().orElse(null);
        UUID publicId = jdbc.queryForObject(
                "INSERT INTO gift_card_orders (business_id, buyer_email, buyer_name, amount, currency, recipient_name, "
                + "recipient_email, message, locale) VALUES (?,?,?,?,?,?,?,?,?) RETURNING public_id",
                UUID.class, businessId, buyerEmail, buyerName, amount, currency, name, to, message, locale);
        String salon = jdbc.queryForObject("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
        String url = payments.createPurchaseSession("Gift card - " + salon, amount, currency,
                redirects.sanitize(r.successUrl()), redirects.sanitize(r.cancelUrl()), buyerEmail,
                Map.of("paymentType", "giftcard", "giftCardOrderId", String.valueOf(publicId),
                        "businessId", String.valueOf(businessId)));
        return Map.of("checkoutUrl", url);
    }

    /**
     * Webhook: the checkout was paid. The order's PENDING to PAID flip is the idempotency gate, so a
     * redelivered event creates no second card and sends no second email. A payment whose amount is
     * not the order's is left unissued and logged, never trusted.
     */
    @Transactional
    public void onPaid(JsonNode object) {
        UUID publicId = WalletService.parse(object.path("metadata").path("giftCardOrderId").asText(""));
        if (publicId == null) {
            log.warn("Stripe gift card event carried no usable order id");
            return;
        }
        List<Map<String, Object>> found = jdbc.queryForList(
                "SELECT id, amount FROM gift_card_orders WHERE public_id = ? AND status = 'PENDING' FOR UPDATE", publicId);
        if (found.isEmpty()) {
            log.info("Gift card order {} was already settled (or is unknown)", publicId);
            return;
        }
        BigDecimal expected = (BigDecimal) found.get(0).get("amount");
        if (object.hasNonNull("amount_total") && object.path("amount_total").asLong() != PaymentService.toCents(expected)) {
            log.error("Gift card order {} was paid {} cents, expected {} - no card issued", publicId,
                    object.path("amount_total").asLong(), PaymentService.toCents(expected));
            return;
        }
        jdbc.update("UPDATE gift_card_orders SET status = 'PAID', paid_at = NOW(), "
                + "stripe_payment_intent = COALESCE(?, stripe_payment_intent) WHERE public_id = ? AND status = 'PENDING'",
                object.path("payment_intent").asText(null), publicId);
        Map<String, Object> o = jdbc.queryForMap(
                "SELECT id, business_id, amount, currency, buyer_name, recipient_name, recipient_email, message, locale "
                + "FROM gift_card_orders WHERE public_id = ?", publicId);
        long orderId = ((Number) o.get("id")).longValue();
        long businessId = ((Number) o.get("business_id")).longValue();
        BigDecimal amount = (BigDecimal) o.get("amount");
        String recipientEmail = (String) o.get("recipient_email");
        // The card was paid to booqi: booqi owes the salon that amount minus commission (idempotent on the order).
        if (settlementApi != null) {
            settlementApi.recordOnlinePayment(businessId, null, object.path("payment_intent").asText(null),
                    "gift:" + publicId, amount);
        }
        long cardId = storedValue.issueOnlineGiftCard(businessId, amount, recipientEmail, orderId);
        jdbc.update("UPDATE gift_card_orders SET gift_card_id = ? WHERE id = ?", cardId, orderId);
        String salon = jdbc.queryForObject("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
        messages.sendGiftCardReceived(recipientEmail, businessId, salon, (String) o.get("recipient_name"),
                (String) o.get("buyer_name"), (String) o.get("message"), amount, (String) o.get("currency"),
                storedValue.giftCardCode(cardId), (String) o.get("locale"));
    }

    /** Hub: the salon's gift cards, newest first; online sales carry who bought them and for whom. */
    public List<Map<String, Object>> listForBusiness(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT CAST(g.public_id AS VARCHAR) AS id, g.code, g.initial_amount, g.balance, g.status, g.source, "
                + "g.issued_to_email, g.expires_at, g.created_at, o.buyer_email, o.buyer_name, o.recipient_name, "
                + "o.recipient_email FROM gift_cards g LEFT JOIN gift_card_orders o ON o.id = g.order_id "
                + "WHERE g.business_id = ? ORDER BY g.created_at DESC, g.id DESC LIMIT 200", businessId);
        for (Map<String, Object> r : rows) {
            String code = String.valueOf(r.remove("code"));   // bearer value: only the tail is ever listed
            r.put("codeTail", code.length() > 4 ? code.substring(code.length() - 4) : code);
            r.put("currency", settings.currencyOf(businessId));
        }
        return rows;
    }

    /** Hub: the settings view plus how many online sales the salon has had. */
    public Map<String, Object> summary(long businessId) {
        Map<String, Object> out = new LinkedHashMap<>(settings.hubView(businessId));
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM gift_card_orders WHERE business_id = ? AND status = 'PAID'", Integer.class, businessId);
        out.put("onlineSales", n == null ? 0 : n);
        return out;
    }

    private static String clean(String v, int max) {
        if (v == null) return null;
        String t = v.trim();
        if (t.isEmpty()) return null;
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}

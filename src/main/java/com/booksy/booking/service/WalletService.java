package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.web.RedirectUrlValidator;

/**
 * FG-W6-06: the client wallet. A customer tops up a balance at one salon through Stripe Checkout;
 * the amount is checked against the salon's limits here, and the money only becomes credit when
 * the verified webhook says it was paid. The credit lives in the FG-W6-07 ledger (per client row,
 * so per customer and salon). No cash-out: the only way money leaves is a Stripe refund of the
 * unused part of one top-up, started by the salon.
 */
@Service
@Slf4j
public class WalletService {

    private final JdbcTemplate jdbc;
    private final PaymentService payments;
    private final ClientBalanceService balances;
    private final OnlineSalesSettingsService settings;
    private final ClientService clients;
    private final RedirectUrlValidator redirects;

    public WalletService(JdbcTemplate jdbc, PaymentService payments, ClientBalanceService balances,
                         OnlineSalesSettingsService settings, ClientService clients, RedirectUrlValidator redirects) {
        this.jdbc = jdbc;
        this.payments = payments;
        this.balances = balances;
        this.settings = settings;
        this.clients = clients;
        this.redirects = redirects;
    }

    /** The signed-in customer's wallet at one salon; the client row is only looked up, never created. */
    public Map<String, Object> customerView(String email, long businessId) {
        OnlineSalesSettingsService.Settings s = settings.get(businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        boolean on = payments.isOnlinePaymentsLive() && s.walletEnabled();
        out.put("enabled", on);
        out.put("currency", settings.currencyOf(businessId));
        out.put("min", s.walletMin());
        out.put("max", s.walletMax());
        Long clientId = clientOf(businessId, email);
        BigDecimal credit = clientId == null ? BigDecimal.ZERO.setScale(2) : balances.credit(clientId);
        out.put("credit", credit);
        out.put("balance", clientId == null ? BigDecimal.ZERO.setScale(2) : balances.balance(clientId));
        out.put("entries", clientId == null ? List.of() : jdbc.queryForList(
                "SELECT kind, amount, created_at FROM client_balance_entries WHERE client_id = ? "
                + "AND kind IN ('TOPUP','TOPUP_REFUND','SPEND','SPEND_RETURN') ORDER BY created_at DESC, id DESC LIMIT 20",
                clientId));
        return out;
    }

    /** Opens Checkout for a top-up. The amount is the customer's choice, held to the salon's limits. */
    @Transactional
    public Map<String, String> startTopUp(String email, long businessId, BigDecimal amount, String successUrl,
                                          String cancelUrl) {
        payments.requireOnlinePaymentsLive();
        if (!payments.isOnlineEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Online payments are not switched on");
        }
        OnlineSalesSettingsService.Settings s = settings.get(businessId);
        if (!s.walletEnabled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This salon does not take wallet top-ups");
        }
        if (amount == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount is required");
        BigDecimal amt = OnlineSalesSettingsService.money(amount);
        if (amt.compareTo(s.walletMin()) < 0 || amt.compareTo(s.walletMax()) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The amount must be between " + s.walletMin() + " and " + s.walletMax());
        }
        Long clientId = clients.resolveOrCreate(businessId, nameOf(email), email, null);
        if (clientId == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Could not open a client record");
        String currency = settings.currencyOf(businessId);
        Map<String, Object> row = jdbc.queryForMap(
                "INSERT INTO wallet_topups (business_id, client_id, buyer_email, amount, currency) "
                + "VALUES (?,?,?,?,?) RETURNING id, public_id", businessId, clientId, email, amt, currency);
        UUID publicId = (UUID) row.get("public_id");
        String salon = jdbc.queryForObject("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
        String url = payments.createPurchaseSession("Wallet top-up - " + salon, amt, currency,
                redirects.sanitize(successUrl), redirects.sanitize(cancelUrl), email,
                Map.of("paymentType", "wallet_topup", "topUpId", publicId.toString(),
                        "businessId", String.valueOf(businessId)));
        return Map.of("checkoutUrl", url);
    }

    /**
     * Webhook: the top-up's checkout was paid. Idempotent: only the PENDING to PAID flip credits
     * the wallet, so a redelivered event (or a second event for the same session) credits nothing.
     */
    @Transactional
    public void onPaid(JsonNode object) {
        String id = object.path("metadata").path("topUpId").asText("");
        UUID publicId = parse(id);
        if (publicId == null) {
            log.warn("Stripe wallet event carried no usable topUpId");
            return;
        }
        String intent = object.path("payment_intent").asText(null);
        List<Map<String, Object>> flipped = jdbc.queryForList(
                "UPDATE wallet_topups SET status = 'PAID', paid_at = NOW(), "
                + "stripe_payment_intent = COALESCE(?, stripe_payment_intent) "
                + "WHERE public_id = ? AND status = 'PENDING' RETURNING id, business_id, client_id, amount",
                intent, publicId);
        if (flipped.isEmpty()) {
            log.info("Wallet top-up {} was already settled (or is unknown)", publicId);
            return;
        }
        Map<String, Object> t = flipped.get(0);
        balances.creditTopUp(((Number) t.get("business_id")).longValue(), ((Number) t.get("client_id")).longValue(),
                ((Number) t.get("id")).longValue(), (BigDecimal) t.get("amount"));
    }

    /** Hub: a client's top-ups with how much of each can still be refunded. */
    public List<Map<String, Object>> topUps(long businessId, long clientId) {
        BigDecimal credit = balances.credit(clientId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT public_id, amount, refunded_amount, currency, paid_at FROM wallet_topups "
                + "WHERE business_id = ? AND client_id = ? AND status = 'PAID' ORDER BY paid_at DESC LIMIT 20",
                businessId, clientId);
        for (Map<String, Object> r : rows) {
            r.put("id", String.valueOf(r.remove("public_id")));
            r.put("refundable", refundable((BigDecimal) r.get("amount"), (BigDecimal) r.get("refunded_amount"), credit));
        }
        return rows;
    }

    /**
     * Hub: refund the unused part of one top-up through the Stripe Refund API. The most that can go
     * back is what that top-up still has unrefunded, and never more than the credit still in the
     * wallet, so spent money is never paid out. The client row is locked, so two refunds cannot both
     * count the same credit; the Stripe idempotency key makes a retried call refund once.
     */
    @Transactional
    public Map<String, Object> refundTopUp(long businessId, long clientId, UUID topUpPublicId, BigDecimal requested) {
        balances.lockClient(businessId, clientId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, amount, refunded_amount, stripe_payment_intent FROM wallet_topups "
                + "WHERE public_id = ? AND business_id = ? AND client_id = ? AND status = 'PAID' FOR UPDATE",
                topUpPublicId, businessId, clientId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Top-up not found");
        Map<String, Object> t = rows.get(0);
        BigDecimal amount = (BigDecimal) t.get("amount");
        BigDecimal already = (BigDecimal) t.get("refunded_amount");
        BigDecimal max = refundable(amount, already, balances.credit(clientId));
        if (max.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing unused is left to refund from this top-up");
        }
        BigDecimal take = requested == null ? max : OnlineSalesSettingsService.money(requested);
        if (take.signum() <= 0 || take.compareTo(max) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At most " + max + " can be refunded");
        }
        long topUpId = ((Number) t.get("id")).longValue();
        String refundId = payments.refund((String) t.get("stripe_payment_intent"), take, "wallet top-up refund",
                "wallet-topup-" + topUpPublicId + "-" + already.toPlainString() + "-" + take.toPlainString());
        jdbc.update("UPDATE wallet_topups SET refunded_amount = refunded_amount + ? WHERE id = ?", take, topUpId);
        balances.debitTopUpRefund(businessId, clientId, topUpId, take);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("refunded", take);
        out.put("refundId", refundId);
        out.put("credit", balances.credit(clientId));
        return out;
    }

    static BigDecimal refundable(BigDecimal amount, BigDecimal refunded, BigDecimal credit) {
        return amount.subtract(refunded).min(credit).max(BigDecimal.ZERO).setScale(2);
    }

    private Long clientOf(long businessId, String email) {
        return jdbc.query("SELECT id FROM clients WHERE business_id = ? AND status <> 'DELETED' "
                + "AND LOWER(email) = LOWER(?) ORDER BY id LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, businessId, email);
    }

    private String nameOf(String email) {
        List<String> n = jdbc.queryForList("SELECT NULLIF(TRIM(COALESCE(first_name,'') || ' ' || COALESCE(last_name,'')), '') "
                + "FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", String.class, email);
        return n.isEmpty() ? null : n.get(0);
    }

    static UUID parse(String id) {
        try {
            return id == null || id.isBlank() ? null : UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}

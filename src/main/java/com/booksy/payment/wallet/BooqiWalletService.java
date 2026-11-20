package com.booksy.payment.wallet;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.api.WalletApi;

/** Customer-facing wallet operations, the till charge, refunds and the provider webhook. */
@Service
public class BooqiWalletService implements WalletApi {

    private static final Logger log = LoggerFactory.getLogger(BooqiWalletService.class);
    private static final long CODE_TTL_SECONDS = 300;
    private static final int MAX_FAILED_CODES = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final WalletFlag flag;
    private final WalletLedger ledger;
    private final SettlementService settlement;
    private final WalletTopupProvider provider;
    private final org.springframework.transaction.PlatformTransactionManager txManager;

    public BooqiWalletService(JdbcTemplate jdbc, WalletFlag flag, WalletLedger ledger, SettlementService settlement,
                         WalletTopupProvider provider, org.springframework.transaction.PlatformTransactionManager txManager) {
        this.txManager = txManager;
        this.jdbc = jdbc;
        this.flag = flag;
        this.ledger = ledger;
        this.settlement = settlement;
        this.provider = provider;
    }

    @Override
    public boolean isEnabled() {
        return flag.enabled();
    }

    // ----- the customer's side -----

    public long userId(String email) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM users WHERE lower(email) = lower(?)", Long.class, email);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unknown user");
        return ids.get(0);
    }

    public Map<String, Object> view(String email) {
        long wallet = ledger.walletOf(userId(email));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("balance", ledger.balance(wallet));
        out.put("currency", "AZN");
        out.put("topupMin", flag.topupMin());
        out.put("topupMax", flag.topupMax());
        return out;
    }

    public Map<String, Object> history(String email, int page) {
        long wallet = ledger.walletOf(userId(email));
        int p = Math.max(0, page);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT t.id, t.type, t.amount, t.balance_after, t.created_at, b.name AS business_name "
                + "FROM wallet_transactions t LEFT JOIN businesses b ON b.id = t.business_id "
                + "WHERE t.wallet_id = ? ORDER BY t.id DESC LIMIT 21 OFFSET ?", wallet, p * 20);
        boolean more = rows.size() > 20;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", more ? rows.subList(0, 20) : rows);
        out.put("hasMore", more);
        return out;
    }

    @Transactional
    public Map<String, String> startTopup(String email, BigDecimal amount, String successUrl, String cancelUrl) {
        BigDecimal amt = amount == null ? BigDecimal.ZERO : amount.setScale(2, RoundingMode.HALF_UP);
        if (amt.compareTo(flag.topupMin()) < 0 || amt.compareTo(flag.topupMax()) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Top-up must be between " + flag.topupMin() + " and " + flag.topupMax());
        }
        long wallet = ledger.walletOf(userId(email));
        Long topupId = jdbc.queryForObject("INSERT INTO booqi_wallet_topups (wallet_id, amount, provider) "
                + "VALUES (?,?,?) RETURNING id", Long.class, wallet, amt, provider.name());
        WalletTopupProvider.Started s = provider.start(new WalletTopupProvider.Request(
                String.valueOf(topupId), amt, "AZN", email, successUrl, cancelUrl));
        jdbc.update("UPDATE booqi_wallet_topups SET provider_ref = ? WHERE id = ?", s.providerRef(), topupId);
        return Map.of("url", s.url());
    }

    /**
     * The customer is back from the payment page: ask the provider whether it was paid and credit
     * once if so. Same effect as the webhook, which may be late or not configured; whichever
     * arrives first credits, the other is a no-op.
     */
    @Transactional
    public Map<String, Object> confirmTopup(String email, String providerRef) {
        long wallet = ledger.walletOf(userId(email));
        List<Map<String, Object>> t = jdbc.queryForList("SELECT id FROM booqi_wallet_topups WHERE wallet_id = ? "
                + "AND provider_ref = ?", wallet, providerRef);
        if (t.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        WalletTopupProvider.Verified v = provider.verify(providerRef);
        if (v.paid() && String.valueOf(t.get(0).get("id")).equals(v.topupRef())) {
            onTopupPaid(providerRef, v.topupRef(), v.amount());
        }
        return view(email);
    }

    @Override
    @Transactional
    public void onTopupPaid(String providerRef, String topupRef, BigDecimal amountPaid) {
        long topupId;
        try {
            topupId = Long.parseLong(topupRef);
        } catch (Exception e) {
            log.warn("Wallet top-up event with a bad reference: {}", topupRef);
            return;
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, wallet_id, amount, status, provider_ref FROM booqi_wallet_topups WHERE id = ? FOR UPDATE", topupId);
        if (rows.isEmpty()) {
            log.warn("Wallet top-up event for an unknown top-up {}", topupId);
            return;
        }
        Map<String, Object> t = rows.get(0);
        if (!"PENDING".equals(t.get("status"))) return;   // a redelivery
        BigDecimal amount = ((BigDecimal) t.get("amount")).setScale(2, RoundingMode.HALF_UP);
        if (providerRef != null && t.get("provider_ref") != null && !providerRef.equals(t.get("provider_ref"))) {
            log.warn("Wallet top-up {} paid under a different session {}", topupId, providerRef);
            return;
        }
        // The amount credited is the one we asked for; a different amount paid is never credited blindly.
        if (amountPaid != null && amountPaid.setScale(2, RoundingMode.HALF_UP).compareTo(amount) != 0) {
            log.error("Wallet top-up {} paid {} but asked {} - not credited", topupId, amountPaid, amount);
            return;
        }
        ledger.apply(((Number) t.get("wallet_id")).longValue(), "TOPUP", amount, "topup:" + topupId, null, null,
                provider.name() + ":" + providerRef, null, "provider");
        jdbc.update("UPDATE booqi_wallet_topups SET status = 'PAID', paid_at = NOW() WHERE id = ?", topupId);
    }

    // ----- pay code (shown at the till) -----

    private static String hash(String code) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public Map<String, Object> newPayCode(String email) {
        long wallet = ledger.walletOf(userId(email));
        jdbc.update("UPDATE wallet_pay_codes SET used_at = NOW() WHERE wallet_id = ? AND used_at IS NULL", wallet);
        String code;
        do {
            code = String.format("%08d", RANDOM.nextInt(100_000_000));
        } while (!jdbc.queryForList("SELECT 1 FROM wallet_pay_codes WHERE code_hash = ? AND used_at IS NULL "
                + "AND expires_at > NOW()", hash(code)).isEmpty());
        Instant exp = Instant.now().plusSeconds(CODE_TTL_SECONDS);
        // Expiry is computed by the database clock, the same one that later compares it.
        jdbc.update("INSERT INTO wallet_pay_codes (wallet_id, code_hash, expires_at) "
                + "VALUES (?,?, NOW() + (? * INTERVAL '1 second'))", wallet, hash(code), CODE_TTL_SECONDS);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("expiresAt", exp.toString());
        out.put("expiresInSeconds", CODE_TTL_SECONDS);
        return out;
    }

    // ----- WalletApi: till charge, refunds -----

    @Override
    @Transactional
    public PosCharge chargeByCode(long businessId, String rawCode, BigDecimal amount, String idempotencyKey) {
        flag.require();
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must be above zero");
        }
        BigDecimal amt = amount.setScale(2, RoundingMode.HALF_UP);
        String key = "pos:" + (idempotencyKey == null || idempotencyKey.isBlank() ? java.util.UUID.randomUUID() : idempotencyKey);
        List<Map<String, Object>> replay = jdbc.queryForList("SELECT id, amount, wallet_id FROM wallet_transactions "
                + "WHERE idempotency_key = ?", key);
        if (!replay.isEmpty()) {
            return new PosCharge(((Number) replay.get(0).get("id")).longValue(),
                    ((BigDecimal) replay.get(0).get("amount")).negate(), nameOf(((Number) replay.get(0).get("wallet_id")).longValue()), true);
        }
        Integer failures = jdbc.queryForObject("SELECT COUNT(*) FROM wallet_code_failures WHERE business_id = ? "
                + "AND created_at > NOW() - INTERVAL '10 minutes'", Integer.class, businessId);
        if (failures != null && failures >= MAX_FAILED_CODES) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many wrong codes, try again later");
        }
        String code = rawCode == null ? "" : rawCode.replaceAll("\\s|-", "");
        List<Map<String, Object>> found = code.matches("\\d{8}") ? jdbc.queryForList(
                "SELECT id, wallet_id FROM wallet_pay_codes WHERE code_hash = ? AND used_at IS NULL "
                + "AND expires_at > NOW() FOR UPDATE", hash(code)) : List.of();
        if (found.isEmpty()) {
            recordFailure(businessId);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The code is wrong or has expired");
        }
        long codeId = ((Number) found.get(0).get("id")).longValue();
        long wallet = ((Number) found.get(0).get("wallet_id")).longValue();
        jdbc.update("UPDATE wallet_pay_codes SET used_at = NOW() WHERE id = ?", codeId);
        WalletLedger.Applied a = ledger.apply(wallet, "PAYMENT", amt.negate(), key, businessId, null,
                "pos", null, "pos:" + businessId);
        settlement.createPayable(businessId, a.txnId(), null, amt);
        return new PosCharge(a.txnId(), amt, nameOf(wallet), false);
    }

    /** Written outside the charge's transaction, so the failure survives the rollback that follows. */
    private void recordFailure(long businessId) {
        org.springframework.transaction.support.TransactionTemplate tt =
                new org.springframework.transaction.support.TransactionTemplate(txManager);
        tt.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tt.executeWithoutResult(st -> jdbc.update("INSERT INTO wallet_code_failures (business_id) VALUES (?)", businessId));
    }

    private String nameOf(long walletId) {
        List<String> n = jdbc.queryForList("SELECT TRIM(COALESCE(u.first_name,'') || ' ' || COALESCE(u.last_name,'')) "
                + "FROM booqi_wallets w JOIN users u ON u.id = w.user_id WHERE w.id = ?", String.class, walletId);
        return n.isEmpty() ? "" : n.get(0);
    }

    @Override
    @Transactional
    public void attachSale(long txnId, long saleId) {
        jdbc.update("UPDATE wallet_transactions SET sale_id = ? WHERE id = ? AND sale_id IS NULL", saleId, txnId);
        settlement.linkSale(txnId, saleId);
    }

    @Override
    @Transactional
    public void reverseCharge(long txnId, String reason) {
        List<Map<String, Object>> t = jdbc.queryForList("SELECT wallet_id, amount, business_id FROM wallet_transactions "
                + "WHERE id = ? AND type = 'PAYMENT'", txnId);
        if (t.isEmpty()) return;
        BigDecimal amt = ((BigDecimal) t.get(0).get("amount")).negate();
        ledger.apply(((Number) t.get(0).get("wallet_id")).longValue(), "REFUND", amt, "rev:" + txnId,
                (Long) t.get(0).get("business_id"), null, "reverse:" + txnId, reason, "system");
        settlement.voidFor(txnId);
    }

    @Override
    public BigDecimal refundableOnSale(long saleId) {
        BigDecimal paid = jdbc.queryForObject("SELECT COALESCE(SUM(-amount), 0) FROM wallet_transactions "
                + "WHERE sale_id = ? AND type = 'PAYMENT'", BigDecimal.class, saleId);
        BigDecimal back = jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM wallet_transactions "
                + "WHERE sale_id = ? AND type = 'REFUND' AND idempotency_key LIKE 'salerefund:%'", BigDecimal.class, saleId);
        return paid.subtract(back).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    @Override
    @Transactional
    public BigDecimal refundSale(long saleId, BigDecimal amount, String idempotencyKey) {
        List<Map<String, Object>> pay = jdbc.queryForList("SELECT wallet_id, business_id FROM wallet_transactions "
                + "WHERE sale_id = ? AND type = 'PAYMENT' ORDER BY id LIMIT 1", saleId);
        if (pay.isEmpty()) return BigDecimal.ZERO;
        long wallet = ((Number) pay.get(0).get("wallet_id")).longValue();
        long businessId = ((Number) pay.get(0).get("business_id")).longValue();
        // serialise refunds of this wallet before measuring what is left
        jdbc.queryForObject("SELECT id FROM booqi_wallets WHERE id = ? FOR UPDATE", Long.class, wallet);
        BigDecimal part = amount.min(refundableOnSale(saleId)).setScale(2, RoundingMode.HALF_UP);
        if (part.signum() <= 0) return BigDecimal.ZERO;
        WalletLedger.Applied a = ledger.apply(wallet, "REFUND", part, "salerefund:" + idempotencyKey, businessId,
                saleId, "sale-refund", null, "pos:" + businessId);
        if (!a.replay()) settlement.offset(businessId, a.txnId(), saleId, part);
        return part;
    }
}

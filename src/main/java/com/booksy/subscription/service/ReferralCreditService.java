package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.growth.api.PlatformReferralApi;
import com.booksy.platform.payments.billing.BillingCustomers;
import com.booksy.platform.payments.billing.BillingProvider;

/**
 * Salon referral reward: when a referred salon's first PAID subscription invoice succeeds, the
 * referring salon gets one free month as a credit on its provider customer balance (taken off its
 * next invoice automatically). The old approximation (first completed appointment) is gone.
 *
 * <p>Idempotent in three layers: the "became paying" flip happens once (growth), the ledger row
 * {@code billing_credits.source_key} is unique, and the provider write carries an idempotency key.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReferralCreditService {

    private final JdbcTemplate jdbc;
    private final PlatformReferralApi referrals;
    private final BillingProvider provider;
    private final BillingCustomers customers;

    /** Called when a subscription invoice with a real payment succeeded for {@code businessId}. */
    public void onSubscriptionPaid(long businessId) {
        PlatformReferralApi.SalonReward reward = referrals.markSalonBecamePaying(businessId);
        if (reward != null) credit(reward.usageId(), reward.referrerBusinessId());
    }

    /** Retries rewards that were marked but could not be credited (provider down). Safe to run any time. */
    public int creditPending() {
        if (!provider.enabled()) return 0;
        int n = 0;
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT u.id, u.business_id AS referrer FROM referral_usages u JOIN referral_codes c ON c.id = u.referral_code_id "
                + "WHERE c.type = 'BUSINESS_REFERRAL' AND c.reward_tier = 'FREE_MONTH' AND u.status = 'REWARDED' "
                + "AND u.reward_applied_at IS NULL ORDER BY u.id")) {
            if (credit(((Number) r.get("id")).longValue(), ((Number) r.get("referrer")).longValue())) n++;
        }
        return n;
    }

    /** @return true when the credit is (now) recorded as applied */
    boolean credit(long usageId, long referrerBusinessId) {
        String sourceKey = "referral:" + usageId;
        try {
            Integer done = jdbc.queryForObject("SELECT COUNT(*) FROM billing_credits WHERE source_key = ?", Integer.class, sourceKey);
            if (done != null && done > 0) {
                referrals.markSalonRewardApplied(usageId);
                return true;
            }
            if (!provider.enabled()) return false;   // stays marked, retried by creditPending
            Map<String, Object> month = freeMonthValue(referrerBusinessId);
            if (month == null) {
                log.warn("No plan price to credit a free month to business {} (usage {})", referrerBusinessId, usageId);
                return false;
            }
            BigDecimal amount = (BigDecimal) month.get("amount");
            String currency = (String) month.get("currency");
            String ref = provider.creditCustomerBalance(customers.ensureCustomer(referrerBusinessId), amount, currency,
                    "booqi referral: one free month", "referral-credit-" + usageId);
            jdbc.update("INSERT INTO billing_credits (business_id, kind, amount, currency, source_key, provider_ref) "
                    + "VALUES (?, 'REFERRAL', ?, ?, ?, ?) ON CONFLICT (source_key) DO NOTHING",
                    referrerBusinessId, amount, currency, sourceKey, ref);
            referrals.markSalonRewardApplied(usageId);
            log.info("Referral free month ({} {}) credited to business {}", amount, currency, referrerBusinessId);
            return true;
        } catch (RuntimeException e) {
            log.warn("Referral credit for usage {} failed (will retry): {}", usageId, e.toString());
            return false;
        }
    }

    /**
     * A month is worth the referrer's own paid plan price; a referrer on no paid plan gets the
     * cheapest paid active plan of its country (the "Salon" tier).
     */
    private Map<String, Object> freeMonthValue(long referrerBusinessId) {
        List<Map<String, Object>> own = jdbc.queryForList(
                "SELECT p.monthly_price AS amount, p.currency FROM business_subscriptions s JOIN billing_plans p ON p.id = s.plan_id "
                + "WHERE s.business_id = ? AND p.monthly_price > 0", referrerBusinessId);
        if (!own.isEmpty()) return own.get(0);
        List<Map<String, Object>> cheapest = jdbc.queryForList(
                "SELECT p.monthly_price AS amount, p.currency FROM billing_plans p JOIN businesses b ON b.country_code = p.country_code "
                + "WHERE b.id = ? AND p.active AND p.monthly_price > 0 ORDER BY p.monthly_price LIMIT 1", referrerBusinessId);
        return cheapest.isEmpty() ? null : cheapest.get(0);
    }
}

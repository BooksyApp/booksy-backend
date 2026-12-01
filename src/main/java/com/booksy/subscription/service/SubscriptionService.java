package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.billing.BillingCustomers;
import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.payments.billing.BillingProviderException;
import com.booksy.platform.pricing.SalonPriceOverrides;
import com.booksy.subscription.dto.SubscriptionStatusDto;
import com.booksy.subscription.model.BusinessSubscription;
import com.booksy.subscription.repository.BusinessSubscriptionRepository;

/**
 * Platform subscription billing: a SALON paying booqi for a plan. Distinct from the booking
 * payment flow, where a customer pays a salon. Talks to the payment provider only through
 * {@link BillingProvider}.
 *
 * <h2>State machine (webhook-driven)</h2>
 * <pre>
 *  (none) --subscription.created--> TRIALING | ACTIVE | INCOMPLETE
 *  TRIALING|ACTIVE --invoice.payment_failed--> PAST_DUE   (grace clock starts once)
 *  PAST_DUE --invoice.paid--> ACTIVE                       (grace cleared)
 *  any --subscription.deleted--> CANCELLED                 (terminal for that provider subscription)
 * </pre>
 * Events can arrive out of order, so a CANCELLED subscription is never revived by a late update.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionService {

    private final BusinessSubscriptionRepository repository;
    private final JdbcTemplate jdbc;
    private final BillingProvider provider;
    private final BillingPlanService plans;
    private final BillingCustomers customers;

    // ----- reads -----

    public SubscriptionStatusDto getStatus(Long businessId) {
        return repository.findByBusinessId(businessId)
                .map(s -> new SubscriptionStatusDto(businessId, s.getPlanKey(), s.getStatus(), s.getCurrentPeriodEnd()))
                .orElseGet(() -> SubscriptionStatusDto.none(businessId));
    }

    public int graceDays() {
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = 'billing.grace_days'", String.class);
            return v.isEmpty() ? 7 : Math.max(0, Math.min(60, Integer.parseInt(v.get(0).trim())));
        } catch (Exception e) {
            return 7;
        }
    }

    // ----- salon actions -----

    /**
     * Pick a plan. Free plan: no provider involved. Paid plan with a live subscription: switch the
     * price in place (prorated on an upgrade, from the next period on a downgrade). Otherwise: a
     * provider Checkout, with a trial on the salon's first subscription.
     */
    @Transactional
    /** Whether choosing this plan would charge a card (a paid price), so the endpoint can refuse it while online payment is off. */
    public boolean isPaidChoice(long businessId, UUID planPublicId) {
        if (planPublicId == null) return false;   // choosePlan answers the bad request itself
        Map<String, Object> plan = plans.activeByPublicId(planPublicId, countryOf(businessId));
        return plans.priceFor(businessId, plan).amount().signum() > 0;
    }

    public Map<String, Object> choosePlan(long businessId, UUID planPublicId, String successUrl, String cancelUrl) {
        String country = countryOf(businessId);
        Map<String, Object> plan = plans.activeByPublicId(planPublicId, country);
        long planId = ((Number) plan.get("id")).longValue();
        // The salon's own price for this plan if admin set one, else the country default.
        SalonPriceOverrides.Price effective = plans.priceFor(businessId, plan);
        BigDecimal price = effective.amount();
        Optional<BusinessSubscription> existing = repository.findByBusinessId(businessId);
        boolean live = existing.map(s -> s.getStripeSubscriptionId() != null
                && !"CANCELLED".equals(s.getStatus())).orElse(false);

        if (price.signum() == 0) {
            if (live) {
                // Moving to the free plan: keep what was paid for, stop renewing.
                BusinessSubscription s = existing.get();
                provider.cancelSubscription(s.getStripeSubscriptionId(), true);
                s.setCancelAtPeriodEnd(true);
                repository.save(s);
                return Map.of("action", "CANCEL_SCHEDULED");
            }
            BusinessSubscription s = existing.orElseGet(BusinessSubscription::new);
            s.setBusinessId(businessId);
            s.setPlanKey((String) plan.get("plan_key"));
            s.setPlanId(planId);
            s.setStatus("ACTIVE");
            s.setProvider("none");
            repository.save(s);
            return Map.of("action", "FREE_ACTIVATED");
        }

        if (!provider.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payments are not configured");
        }
        try {
            if (live) {
                BusinessSubscription s = existing.get();
                BigDecimal currentPrice = currentMonthlyPrice(s);
                boolean upgrade = price.compareTo(currentPrice) > 0;
                provider.changeSubscriptionPrice(s.getStripeSubscriptionId(), recurring(plan, effective), upgrade,
                        planMetadata(businessId, plan));
                s.setPlanKey((String) plan.get("plan_key"));
                s.setPlanId(planId);
                s.setCancelAtPeriodEnd(false);
                repository.save(s);
                return Map.of("action", "CHANGED", "upgrade", upgrade);
            }
            String customerId = customers.ensureCustomer(businessId);
            // A trial is for a salon that has never had a paid subscription.
            boolean firstTime = existing.map(s -> s.getStripeSubscriptionId() == null).orElse(true);
            int trialDays = firstTime ? ((Number) plan.get("trial_days")).intValue() : 0;
            BillingProvider.CheckoutLink link = provider.createSubscriptionCheckout(
                    new BillingProvider.SubscriptionCheckout(customerId, recurring(plan, effective), trialDays,
                            com.booksy.platform.web.RedirectUrlValidator.withParam(
                                    successUrl == null ? "" : successUrl, "session_id={CHECKOUT_SESSION_ID}"),
                            cancelUrl == null ? "" : cancelUrl,
                            planMetadata(businessId, plan)));
            return Map.of("action", "CHECKOUT", "checkoutUrl", link.url());
        } catch (BillingProviderException ex) {
            log.error("Billing provider error for business {}: {}", businessId, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Billing provider error");
        }
    }

    @Transactional
    public void cancel(long businessId) {
        BusinessSubscription s = liveOrThrow(businessId);
        try {
            provider.cancelSubscription(s.getStripeSubscriptionId(), true);
        } catch (BillingProviderException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Billing provider error");
        }
        s.setCancelAtPeriodEnd(true);
        repository.save(s);
    }

    @Transactional
    public void resume(long businessId) {
        BusinessSubscription s = liveOrThrow(businessId);
        try {
            provider.resumeSubscription(s.getStripeSubscriptionId());
        } catch (BillingProviderException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Billing provider error");
        }
        s.setCancelAtPeriodEnd(false);
        repository.save(s);
    }

    private BusinessSubscription liveOrThrow(long businessId) {
        return repository.findByBusinessId(businessId)
                .filter(s -> s.getStripeSubscriptionId() != null && !"CANCELLED".equals(s.getStatus()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "No active subscription"));
    }

    /** What this salon pays now for the plan it is on (override or default); zero when it has none. */
    private BigDecimal currentMonthlyPrice(BusinessSubscription s) {
        if (s.getPlanId() == null) return BigDecimal.ZERO;
        List<Map<String, Object>> p = jdbc.queryForList("SELECT * FROM billing_plans WHERE id = ?", s.getPlanId());
        return p.isEmpty() ? BigDecimal.ZERO : plans.priceFor(s.getBusinessId(), p.get(0)).amount();
    }

    private static BillingProvider.RecurringPrice recurring(Map<String, Object> plan, SalonPriceOverrides.Price price) {
        String name = plan.get("name_en") != null ? (String) plan.get("name_en") : (String) plan.get("name_az");
        return new BillingProvider.RecurringPrice("booqi " + name + " (" + plan.get("country_code") + ")",
                price.amount(), price.currency());
    }

    private static Map<String, String> planMetadata(long businessId, Map<String, Object> plan) {
        return Map.of("businessId", String.valueOf(businessId), "planId", String.valueOf(plan.get("public_id")),
                "planKey", String.valueOf(plan.get("plan_key")));
    }

    /**
     * Admin changed this salon's price for {@code planId}: put the new amount on its live
     * subscription. {@code applyNow} true prorates the difference immediately; false keeps the
     * current period as billed and bills the new amount from the next invoice.
     *
     * @return APPLIED_NOW, FROM_NEXT_PERIOD, or NO_SUBSCRIPTION when there is nothing live to change
     */
    @Transactional
    public String reapplyPrice(long businessId, long planId, boolean applyNow) {
        Optional<BusinessSubscription> sub = repository.findByBusinessId(businessId)
                .filter(s -> s.getStripeSubscriptionId() != null && !"CANCELLED".equals(s.getStatus())
                        && s.getPlanId() != null && s.getPlanId() == planId);
        if (sub.isEmpty()) return "NO_SUBSCRIPTION";
        Map<String, Object> plan = plans.planRowById(planId);
        SalonPriceOverrides.Price eff = plans.priceFor(businessId, plan);
        if (eff.amount().signum() == 0) return "NO_SUBSCRIPTION";   // a free price cancels via the plan chooser, not here
        if (!provider.enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payments are not configured");
        try {
            provider.changeSubscriptionPrice(sub.get().getStripeSubscriptionId(), recurring(plan, eff), applyNow,
                    planMetadata(businessId, plan));
        } catch (BillingProviderException ex) {
            log.error("Billing provider error re-pricing business {}: {}", businessId, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Billing provider error");
        }
        return applyNow ? "APPLIED_NOW" : "FROM_NEXT_PERIOD";
    }

    String countryOf(long businessId) {
        List<String> c = jdbc.queryForList("SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
        if (c.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        return c.get(0);
    }

    // ----- webhook-driven state -----

    /** Subscription created/updated: upsert local state from the provider's view. */
    @Transactional
    public void applySubscription(BillingEvent.SubscriptionData d) {
        if (d == null || d.subscriptionId() == null) return;
        Optional<BusinessSubscription> bySub = repository.findByStripeSubscriptionId(d.subscriptionId());
        Long businessId = bySub.map(BusinessSubscription::getBusinessId).orElseGet(() -> resolveBusiness(d));
        if (businessId == null) {
            log.warn("Subscription {} matches no salon; ignored", d.subscriptionId());
            return;
        }
        BusinessSubscription sub = bySub.or(() -> repository.findByBusinessId(businessId)).orElseGet(BusinessSubscription::new);
        // A cancelled provider subscription never comes back; a late "updated" must not revive it.
        if ("CANCELLED".equals(sub.getStatus()) && d.subscriptionId().equals(sub.getStripeSubscriptionId())) {
            return;
        }
        sub.setBusinessId(businessId);
        sub.setStripeSubscriptionId(d.subscriptionId());
        sub.setStripeCustomerId(d.customerId());
        sub.setProvider(provider.id());
        Map<String, Object> plan = resolvePlan(d);
        if (plan != null) {
            sub.setPlanId(((Number) plan.get("id")).longValue());
            sub.setPlanKey((String) plan.get("plan_key"));
        } else if (sub.getPlanKey() == null) {
            sub.setPlanKey(d.metadata().getOrDefault("planKey", "unknown"));
        }
        sub.setStatus(d.status());
        sub.setCancelAtPeriodEnd(d.cancelAtPeriodEnd());
        sub.setCurrentPeriodEnd(utc(d.currentPeriodEnd()));
        sub.setTrialEnd(utc(d.trialEnd()));
        if ("PAST_DUE".equals(d.status())) startDunning(sub);
        else if ("ACTIVE".equals(d.status()) || "TRIALING".equals(d.status())) clearDunning(sub);
        repository.save(sub);
        log.info("Subscription for business {} is {} (plan {})", businessId, sub.getStatus(), sub.getPlanKey());
    }

    @Transactional
    public void applyDeleted(BillingEvent.SubscriptionData d) {
        if (d == null) return;
        repository.findByStripeSubscriptionId(d.subscriptionId()).ifPresent(sub -> {
            sub.setStatus("CANCELLED");
            sub.setCancelAtPeriodEnd(false);
            clearDunning(sub);
            repository.save(sub);
            log.info("Subscription {} for business {} cancelled", d.subscriptionId(), sub.getBusinessId());
        });
    }

    /** invoice.paid: the dunning run (if any) is over. */
    @Transactional
    public void onInvoicePaid(String providerSubscriptionId) {
        if (providerSubscriptionId == null) return;
        repository.findByStripeSubscriptionId(providerSubscriptionId).ifPresent(sub -> {
            if ("CANCELLED".equals(sub.getStatus())) return;
            if ("PAST_DUE".equals(sub.getStatus()) || "INCOMPLETE".equals(sub.getStatus())) sub.setStatus("ACTIVE");
            clearDunning(sub);
            repository.save(sub);
        });
    }

    /** invoice.payment_failed: PAST_DUE, and the grace clock starts on the first failure only. */
    @Transactional
    public void onInvoiceFailed(String providerSubscriptionId) {
        if (providerSubscriptionId == null) return;
        repository.findByStripeSubscriptionId(providerSubscriptionId).ifPresent(sub -> {
            if ("CANCELLED".equals(sub.getStatus())) return;
            sub.setStatus("PAST_DUE");
            startDunning(sub);
            repository.save(sub);
            log.info("Subscription of business {} is past due; grace until {}", sub.getBusinessId(), sub.getGraceUntil());
        });
    }

    @Transactional
    public void onActionRequired(String providerSubscriptionId) {
        if (providerSubscriptionId == null) return;
        repository.findByStripeSubscriptionId(providerSubscriptionId).ifPresent(sub -> {
            sub.setActionRequired(true);
            repository.save(sub);
        });
    }

    private void startDunning(BusinessSubscription sub) {
        if (sub.getPastDueSince() == null) {
            LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
            sub.setPastDueSince(now);
            sub.setGraceUntil(now.plusDays(graceDays()));
        }
    }

    private static void clearDunning(BusinessSubscription sub) {
        sub.setPastDueSince(null);
        sub.setGraceUntil(null);
        sub.setActionRequired(false);
    }

    private Long resolveBusiness(BillingEvent.SubscriptionData d) {
        String fromMeta = d.metadata().get("businessId");
        if (fromMeta != null) {
            try {
                return Long.parseLong(fromMeta);
            } catch (NumberFormatException ignored) {
                // fall through to the customer mapping
            }
        }
        return customers.businessForCustomer(d.customerId());
    }

    private Map<String, Object> resolvePlan(BillingEvent.SubscriptionData d) {
        String planPublic = d.metadata().get("planId");
        if (planPublic != null) {
            try {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT id, plan_key FROM billing_plans WHERE public_id = ?", UUID.fromString(planPublic));
                if (!rows.isEmpty()) return rows.get(0);
            } catch (IllegalArgumentException ignored) {
                // not a uuid: no plan
            }
        }
        return null;
    }

    private static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    /** Overview helper used by the hub and admin: the current local subscription map. */
    public Map<String, Object> subscriptionView(long businessId) {
        Optional<BusinessSubscription> o = repository.findByBusinessId(businessId);
        Map<String, Object> m = new LinkedHashMap<>();
        if (o.isEmpty()) {
            m.put("status", "NONE");
            return m;
        }
        BusinessSubscription s = o.get();
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        m.put("status", s.getStatus());
        m.put("planKey", s.getPlanKey());
        m.put("cancelAtPeriodEnd", s.isCancelAtPeriodEnd());
        m.put("currentPeriodEnd", s.getCurrentPeriodEnd() == null ? null : s.getCurrentPeriodEnd().toString());
        m.put("trialEnd", s.getTrialEnd() == null ? null : s.getTrialEnd().toString());
        boolean pastDue = "PAST_DUE".equals(s.getStatus());
        m.put("pastDue", pastDue);
        m.put("pastDueSince", s.getPastDueSince() == null ? null : s.getPastDueSince().toString());
        m.put("graceUntil", s.getGraceUntil() == null ? null : s.getGraceUntil().toString());
        m.put("restricted", pastDue && s.getGraceUntil() != null && s.getGraceUntil().isBefore(now));
        m.put("actionRequired", s.isActionRequired());
        return m;
    }
}

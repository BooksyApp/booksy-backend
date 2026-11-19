package com.booksy.subscription.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import jakarta.annotation.PostConstruct;

import com.stripe.Stripe;
import com.stripe.exception.StripeException;
import com.stripe.model.checkout.Session;
import com.stripe.param.checkout.SessionCreateParams;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.subscription.config.StripeBillingProperties;
import com.booksy.subscription.dto.SubscriptionStatusDto;
import com.booksy.subscription.model.BusinessSubscription;
import com.booksy.subscription.repository.BusinessSubscriptionRepository;

/**
 * #295: platform subscription/billing — Booksy charging a BUSINESS to use the
 * platform. Distinct from {@code com.booksy.booking.service.PaymentService}, which
 * handles a CUSTOMER's one-off payment to a business for a service.
 *
 * <p>Mirrors the existing Stripe integration's honest-disabled pattern: with
 * {@code stripe.billing.enabled=false} (the default), checkout returns a mock URL and
 * logs instead of silently failing or pretending to charge anyone.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionService {

    private final BusinessSubscriptionRepository repository;
    private final StripeBillingProperties properties;

    @Value("${stripe.secret-key:}")
    private String stripeSecretKey;

    @PostConstruct
    public void init() {
        if (properties.isEnabled() && !stripeSecretKey.isBlank()) {
            Stripe.apiKey = stripeSecretKey;
            log.info("Stripe Billing initialized");
        } else {
            log.info("Stripe Billing disabled (stripe.billing.enabled=false or no key configured)");
        }
    }

    public SubscriptionStatusDto getStatus(Long businessId) {
        return repository.findByBusinessId(businessId)
                .map(s -> new SubscriptionStatusDto(businessId, s.getPlanKey(), s.getStatus(), s.getCurrentPeriodEnd()))
                .orElseGet(() -> SubscriptionStatusDto.none(businessId));
    }

    public String createCheckoutSession(
            Long businessId, String planKey, String customerEmail, String successUrl, String cancelUrl) {
        String priceId = properties.getPlans().get(planKey);
        if (priceId == null || priceId.isBlank()) {
            // #295: the actual price points are a business decision configured via
            // stripe.billing.plans.* — an unknown key means that decision hasn't been
            // made yet for this plan, not a caller error to guess around.
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Unknown or unconfigured plan: " + planKey);
        }
        if (!properties.isEnabled() || stripeSecretKey.isBlank()) {
            log.info("Stripe Billing disabled — returning mock checkout session for business {} plan {}",
                    businessId, planKey);
            return "mock-billing-session-" + businessId + "-" + planKey;
        }
        try {
            SessionCreateParams params = SessionCreateParams.builder()
                    .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                    .setCustomerEmail(customerEmail)
                    .setSuccessUrl(com.booksy.platform.web.RedirectUrlValidator.withParam(
                            successUrl != null ? successUrl : "", "session_id={CHECKOUT_SESSION_ID}"))
                    .setCancelUrl(cancelUrl != null ? cancelUrl : "")
                    .putMetadata("businessId", String.valueOf(businessId))
                    .putMetadata("planKey", planKey)
                    .addLineItem(SessionCreateParams.LineItem.builder()
                            .setQuantity(1L)
                            .setPrice(priceId)
                            .build())
                    .build();
            Session session = Session.create(params);
            log.info("Created Stripe Billing checkout session {} for business {} plan {}",
                    session.getId(), businessId, planKey);
            return session.getUrl();
        } catch (StripeException ex) {
            log.error("Failed to create Stripe Billing session for business {}: {}", businessId, ex.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Billing provider error: " + ex.getMessage());
        }
    }

    /**
     * #295: upsert local subscription state from a Stripe subscription object's
     * fields (already parsed by {@link SubscriptionWebhookService}). Matches by
     * {@code stripeSubscriptionId} first (an update to a known subscription); falls
     * back to {@code businessId} from event metadata on first creation.
     */
    public void upsertFromStripe(Long businessId, String planKey, String stripeCustomerId,
            String stripeSubscriptionId, String stripeStatus, Long currentPeriodEndEpochSeconds) {
        BusinessSubscription sub = repository.findByStripeSubscriptionId(stripeSubscriptionId)
                .or(() -> businessId != null ? repository.findByBusinessId(businessId) : java.util.Optional.empty())
                .orElseGet(BusinessSubscription::new);
        if (businessId != null) sub.setBusinessId(businessId);
        if (planKey != null) sub.setPlanKey(planKey);
        sub.setStripeCustomerId(stripeCustomerId);
        sub.setStripeSubscriptionId(stripeSubscriptionId);
        sub.setStatus(mapStripeStatus(stripeStatus));
        if (currentPeriodEndEpochSeconds != null) {
            sub.setCurrentPeriodEnd(
                    LocalDateTime.ofEpochSecond(currentPeriodEndEpochSeconds, 0, ZoneOffset.UTC));
        }
        repository.save(sub);
        log.info("Subscription for business {} updated to status {} (stripe subscription {})",
                sub.getBusinessId(), sub.getStatus(), stripeSubscriptionId);
    }

    public void markCancelled(String stripeSubscriptionId) {
        repository.findByStripeSubscriptionId(stripeSubscriptionId).ifPresent(sub -> {
            sub.setStatus("CANCELLED");
            repository.save(sub);
            log.info("Subscription {} for business {} cancelled", stripeSubscriptionId, sub.getBusinessId());
        });
    }

    public void markPastDue(String stripeSubscriptionId) {
        repository.findByStripeSubscriptionId(stripeSubscriptionId).ifPresent(sub -> {
            sub.setStatus("PAST_DUE");
            repository.save(sub);
            log.info("Subscription {} for business {} marked past due", stripeSubscriptionId, sub.getBusinessId());
        });
    }

    private static String mapStripeStatus(String stripeStatus) {
        if (stripeStatus == null) return "ACTIVE";
        return switch (stripeStatus) {
            case "trialing" -> "TRIALING";
            case "past_due", "unpaid", "incomplete" -> "PAST_DUE";
            case "canceled", "incomplete_expired" -> "CANCELLED";
            default -> "ACTIVE"; // "active"
        };
    }
}

package com.booksy.subscription.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.subscription.config.StripeBillingProperties;
import com.booksy.subscription.dto.SubscriptionStatusDto;
import com.booksy.subscription.model.BusinessSubscription;
import com.booksy.subscription.repository.BusinessSubscriptionRepository;

/** #295: platform subscription/billing scaffold. */
class SubscriptionServiceTest {

    private BusinessSubscriptionRepository repository;
    private StripeBillingProperties properties;
    private SubscriptionService svc;

    @BeforeEach
    void setUp() {
        repository = mock(BusinessSubscriptionRepository.class);
        properties = new StripeBillingProperties();
        svc = new SubscriptionService(repository, properties);
        ReflectionTestUtils.setField(svc, "stripeSecretKey", "");
        when(repository.save(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void getStatusIsNoneWhenNeverSubscribed() {
        when(repository.findByBusinessId(5L)).thenReturn(Optional.empty());

        SubscriptionStatusDto status = svc.getStatus(5L);

        assertThat(status.status()).isEqualTo("NONE");
        assertThat(status.planKey()).isNull();
    }

    @Test
    void checkoutRejectsAnUnconfiguredPlan() {
        // #295: no price point decided for this plan yet — a config gap, not a caller error.
        assertThatThrownBy(() -> svc.createCheckoutSession(1L, "ENTERPRISE", "a@x.test", null, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("Unknown or unconfigured plan");
    }

    @Test
    void checkoutReturnsAMockSessionWhenBillingIsDisabled() {
        properties.setPlans(Map.of("STARTER", "price_123"));
        // stripe.billing.enabled defaults to false

        String url = svc.createCheckoutSession(1L, "STARTER", "a@x.test", null, null);

        assertThat(url).contains("mock-billing-session").contains("STARTER");
    }

    @Test
    void upsertFromStripeCreatesANewSubscriptionMappingTrialingStatus() {
        when(repository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.empty());
        when(repository.findByBusinessId(5L)).thenReturn(Optional.empty());

        svc.upsertFromStripe(5L, "STARTER", "cus_1", "sub_1", "trialing", 1893456000L);

        org.mockito.ArgumentCaptor<BusinessSubscription> saved =
                org.mockito.ArgumentCaptor.forClass(BusinessSubscription.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo("TRIALING");
        assertThat(saved.getValue().getBusinessId()).isEqualTo(5L);
        assertThat(saved.getValue().getStripeSubscriptionId()).isEqualTo("sub_1");
    }

    @Test
    void markCancelledFlipsAnExistingSubscriptionToCancelled() {
        BusinessSubscription existing = new BusinessSubscription();
        existing.setBusinessId(5L);
        existing.setStatus("ACTIVE");
        existing.setStripeSubscriptionId("sub_1");
        when(repository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.of(existing));

        svc.markCancelled("sub_1");

        assertThat(existing.getStatus()).isEqualTo("CANCELLED");
        verify(repository).save(existing);
    }

    @Test
    void markPastDueFlipsAnExistingSubscription() {
        BusinessSubscription existing = new BusinessSubscription();
        existing.setBusinessId(5L);
        existing.setStatus("ACTIVE");
        existing.setStripeSubscriptionId("sub_1");
        when(repository.findByStripeSubscriptionId("sub_1")).thenReturn(Optional.of(existing));

        svc.markPastDue("sub_1");

        assertThat(existing.getStatus()).isEqualTo("PAST_DUE");
    }
}

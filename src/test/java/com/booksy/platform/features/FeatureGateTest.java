package com.booksy.platform.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.booksy.platform.admin.FeatureFlagService;
import com.booksy.platform.payments.StripeGate;
import com.booksy.platform.web.CodedStatusException;

class FeatureGateTest {

    private final FeatureFlagService flags = mock(FeatureFlagService.class);
    private final FeatureGate gate = new FeatureGate(flags);

    @Test
    void anExplicitOffIs403WithTheFlagKey() {
        when(flags.resolve("promotions", 7L)).thenReturn(Map.of("enabled", false, "decidedBy", "global"));
        assertThatThrownBy(() -> gate.require("promotions", 7L))
                .isInstanceOfSatisfying(CodedStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getCode()).isEqualTo("FEATURE_DISABLED");
                    assertThat(e.getExtras()).containsEntry("flag", "promotions");
                });
    }

    @Test
    void onOrNoRowAtAllKeepsTheDoorOpen() {
        when(flags.resolve("waitlist", 7L)).thenReturn(Map.of("enabled", true, "decidedBy", "global"));
        when(flags.resolve("brand_new", 7L)).thenReturn(Map.of("enabled", false, "decidedBy", "default"));
        assertThatCode(() -> gate.require("waitlist", 7L)).doesNotThrowAnyException();
        assertThatCode(() -> gate.require("brand_new", 7L)).doesNotThrowAnyException();
    }

    @Test
    void onlinePaymentsNeedTheDeploySwitchAndStripe() {
        StripeGate stripe = mock(StripeGate.class);
        when(stripe.isStripeEnabled()).thenReturn(true);
        assertThat(new OnlinePaymentsGate(stripe, true).isLive()).isTrue();
        assertThatThrownBy(() -> new OnlinePaymentsGate(stripe, false).require())
                .isInstanceOfSatisfying(CodedStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(e.getCode()).isEqualTo("ONLINE_PAYMENT_DISABLED");
                });
        when(stripe.isStripeEnabled()).thenReturn(false);
        assertThat(new OnlinePaymentsGate(stripe, true).isLive()).isFalse();
    }
}

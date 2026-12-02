package com.booksy.platform.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.booking.controller.BusinessWaitlistController;
import com.booksy.growth.controller.CustomerLoyaltyCardController;
import com.booksy.growth.controller.LoyaltyCardController;
import com.booksy.growth.controller.LoyaltySettingsController;
import com.booksy.growth.controller.MembershipController;
import com.booksy.growth.controller.PackageController;
import com.booksy.growth.controller.PlatformReferralController;
import com.booksy.growth.controller.PromotionController;
import com.booksy.growth.controller.PublicPassesController;
import com.booksy.growth.service.MembershipService;
import com.booksy.growth.service.PackageService;
import com.booksy.platform.web.CodedStatusException;

/**
 * "Hide at the root" (2026-12-02): while an admin flag is off, every salon-side endpoint of the
 * feature answers 403 FEATURE_DISABLED (+flag) and every public/customer listing comes back empty,
 * before any service is touched (the controllers run with null services: a leak is an NPE).
 */
class FlagHidingEndpointsTest {

    private final FeatureGate features = mock(FeatureGate.class);
    private final Authentication auth = mock(Authentication.class);

    @BeforeEach
    void allOff() {
        when(features.isOff(anyString(), any())).thenReturn(true);
        org.mockito.Mockito.doAnswer(inv -> {
            throw FeatureGate.disabled(inv.getArgument(0));
        }).when(features).require(anyString(), any());
        when(auth.getName()).thenReturn("a@b.c");
    }

    private <T> T gated(Class<T> type) {
        T c = mock(type, withSettings().defaultAnswer(Answers.CALLS_REAL_METHODS));
        ReflectionTestUtils.setField(c, "features", features);
        return c;
    }

    private static void feature(String flag, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(CodedStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(e.getCode()).isEqualTo("FEATURE_DISABLED");
            assertThat(e.getExtras()).containsEntry("flag", flag);
        });
    }

    @Test
    void membershipSalonSideIsClosedAndCustomerListingsAreEmpty() {
        MembershipController c = gated(MembershipController.class);
        feature("memberships", () -> c.list(1L, false));
        feature("memberships", () -> c.members(1L));
        feature("memberships", () -> c.update(1L, 2L, Map.of()));
        feature("memberships", () -> c.deactivate(1L, 2L));
        assertThat(c.offered(auth, 1L)).isEmpty();
        assertThat(c.mine(auth)).isEmpty();
    }

    @Test
    void publicSalonPageOmitsMembershipsAndPrepaidPackages() {
        PublicPassesController c = gated(PublicPassesController.class);
        assertThat(c.memberships(1L)).isEmpty();
        assertThat(c.packages(1L)).isEmpty();
    }

    @Test
    void publicSalonPageListsThemWhileTheFlagsAreOn() {
        MembershipService memberships = mock(MembershipService.class);
        PackageService packages = mock(PackageService.class);
        when(memberships.publicList(anyLong())).thenReturn(List.of(Map.of("id", 1)));
        when(packages.publicList(anyLong())).thenReturn(List.of(Map.of("id", 2)));
        PublicPassesController c = new PublicPassesController(memberships, packages);
        ReflectionTestUtils.setField(c, "features", mock(FeatureGate.class)); // isOff -> false
        assertThat(c.memberships(1L)).hasSize(1);
        assertThat(c.packages(1L)).hasSize(1);
        verify(memberships).publicList(1L);
    }

    @Test
    void prepaidPackagesSalonSideIsClosed() {
        PackageController c = gated(PackageController.class);
        feature("packages", () -> c.list(1L));
        feature("packages", () -> c.forClient(5L));
    }

    @Test
    void stampCardsAreClosedForTheSalonAndEmptyForTheCustomer() {
        LoyaltyCardController cards = gated(LoyaltyCardController.class);
        feature("loyalty_cards", () -> cards.list(1L));
        feature("loyalty_cards", () -> cards.holders(1L, 2L));
        LoyaltySettingsController settings = gated(LoyaltySettingsController.class);
        feature("loyalty_cards", () -> settings.cardHolders(1L));
        CustomerLoyaltyCardController mine = gated(CustomerLoyaltyCardController.class);
        assertThat(mine.mine(auth)).isEmpty();
    }

    @Test
    void salonWaitlistIsClosed() {
        BusinessWaitlistController c = gated(BusinessWaitlistController.class);
        feature("waitlist", () -> c.listForBusiness(1L));
        feature("waitlist", () -> c.remove(1L, 2L));
    }

    @Test
    void referralSummaryAndPromotionQuoteAreClosed() {
        PlatformReferralController r = gated(PlatformReferralController.class);
        feature("platform_referral", () -> r.me(auth));
        PromotionController p = gated(PromotionController.class);
        feature("promotions", () -> p.resume(1L, 2L));
    }
}

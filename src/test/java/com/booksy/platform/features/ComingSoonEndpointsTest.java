package com.booksy.platform.features;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;


import com.booksy.booking.controller.BookingController;
import com.booksy.booking.controller.CustomerBookingController;
import com.booksy.booking.controller.OnlineSalesCustomerController;
import com.booksy.booking.controller.PaymentController;
import com.booksy.booking.controller.PaymentLinkController;
import com.booksy.booking.controller.PublicPackageController;
import com.booksy.booking.controller.WaitlistController;
import com.booksy.booking.dto.PackageBookingCreateRequest;
import com.booksy.booking.dto.RecurringBookingCreateRequest;
import com.booksy.booking.dto.WaitlistRequest;
import com.booksy.growth.controller.GiftCardController;
import com.booksy.growth.controller.MembershipController;
import com.booksy.growth.controller.PlatformReferralController;
import com.booksy.growth.controller.PromotionController;
import com.booksy.growth.dto.IssueGiftCardRequest;
import com.booksy.growth.service.PromotionService;
import com.booksy.payment.StripeConnectController;
import com.booksy.platform.web.CodedStatusException;
import com.booksy.platform.web.GlobalExceptionHandler;
import com.booksy.subscription.controller.SubscriptionController;
import com.booksy.subscription.service.SubscriptionService;

/**
 * Every salon-side door that would start a card payment answers 403 ONLINE_PAYMENT_DISABLED while
 * online payment is off, and every door behind an admin flag answers 403 FEATURE_DISABLED (+ flag)
 * while that flag is off — before any service (or Stripe) is touched.
 */
class ComingSoonEndpointsTest {

    private final FeatureGate features = mock(FeatureGate.class);
    private final OnlinePaymentsGate payments = mock(OnlinePaymentsGate.class);
    private final Authentication auth = mock(Authentication.class);

    @BeforeEach
    void allOff() {
        when(payments.isLive()).thenReturn(false);
        org.mockito.Mockito.doAnswer(inv -> {
            throw FeatureGate.disabled(inv.getArgument(0));
        }).when(features).require(anyString(), any());
        when(auth.getName()).thenReturn("a@b.c");
    }

    /** The controller's own code with null services: a gate that lets the call through fails the test with an NPE. */
    private <T> T gated(Class<T> type) {
        T c = mock(type, withSettings().defaultAnswer(Answers.CALLS_REAL_METHODS));
        ReflectionTestUtils.setField(c, "features", features);
        if (hasField(type, "onlinePayments")) {
            ReflectionTestUtils.setField(c, "onlinePayments", payments);
        }
        return c;
    }

    private static boolean hasField(Class<?> type, String name) {
        try {
            type.getDeclaredField(name);
            return true;
        } catch (NoSuchFieldException e) {
            return false;
        }
    }

    private <T> T paymentGated(Class<T> type) {
        T c = mock(type, withSettings().defaultAnswer(Answers.CALLS_REAL_METHODS));
        ReflectionTestUtils.setField(c, "onlinePayments", payments);
        return c;
    }

    private static void payment(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(CodedStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(e.getCode()).isEqualTo("ONLINE_PAYMENT_DISABLED");
        });
    }

    private static void feature(String flag, Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(CodedStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(e.getCode()).isEqualTo("FEATURE_DISABLED");
            assertThat(e.getExtras()).containsEntry("flag", flag);
        });
    }

    // ----- promotion (ads): flag first, then card -----

    @Test
    void promotionBuyAndCheckoutAreClosedByTheFlag() {
        PromotionController c = gated(PromotionController.class);
        feature("promotions", () -> c.buy(1L, new PromotionController.BuyRequest(UUID.randomUUID()), null));
        feature("promotions", () -> c.checkout(1L, 2L, null, null));
    }

    @Test
    void promotionWithTheFlagOnIsStillClosedWhileCardsAreOff() {
        PromotionService service = mock(PromotionService.class);
        PromotionController c = new PromotionController(service);
        ReflectionTestUtils.setField(c, "features", mock(FeatureGate.class));   // flag on
        ReflectionTestUtils.setField(c, "onlinePayments", payments);
        payment(() -> c.buy(1L, new PromotionController.BuyRequest(UUID.randomUUID()), null));
        payment(() -> c.checkout(1L, 2L, null, null));
        verify(service, never()).buyPackage(anyLong(), any(), any());
        verify(service, never()).checkoutUrl(anyLong(), anyLong(), any(), any(), any());
    }

    @Test
    void promotionOverHttpIs403WithTheCode() throws Exception {
        PromotionService service = mock(PromotionService.class);
        PromotionController c = new PromotionController(service);
        ReflectionTestUtils.setField(c, "features", features);
        ReflectionTestUtils.setField(c, "onlinePayments", payments);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(c).setControllerAdvice(new GlobalExceptionHandler()).build();
        mvc.perform(post("/api/businesses/1/promotion").contentType("application/json").content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FEATURE_DISABLED"))
                .andExpect(jsonPath("$.flag").value("promotions"));
    }

    // ----- subscription / billing -----

    @Test
    void paidPlanCheckoutMessagePacksAndChargesNeedOnlinePayment() {
        SubscriptionController c = paymentGated(SubscriptionController.class);
        SubscriptionService subs = mock(SubscriptionService.class);
        ReflectionTestUtils.setField(c, "subscriptionService", subs);
        UUID plan = UUID.randomUUID();
        when(subs.isPaidChoice(1L, plan)).thenReturn(true);
        payment(() -> c.createCheckout(1L, null));
        payment(() -> c.choose(1L, Map.of("planId", plan.toString())));
        payment(() -> c.purchase(1L, Map.of("packId", UUID.randomUUID().toString())));
        payment(() -> c.payCharge(1L, UUID.randomUUID().toString(), null));
        verify(subs, never()).choosePlan(anyLong(), any(), any(), any());
    }

    @Test
    void theFreePlanStaysAvailable() {
        SubscriptionController c = paymentGated(SubscriptionController.class);
        SubscriptionService subs = mock(SubscriptionService.class);
        ReflectionTestUtils.setField(c, "subscriptionService", subs);
        ReflectionTestUtils.setField(c, "redirectUrls", mock(com.booksy.platform.web.RedirectUrlValidator.class));
        UUID plan = UUID.randomUUID();
        when(subs.isPaidChoice(1L, plan)).thenReturn(false);
        when(subs.choosePlan(anyLong(), any(), any(), any())).thenReturn(Map.of("action", "FREE_ACTIVATED"));
        assertThat(c.choose(1L, Map.of("planId", plan.toString()))).containsEntry("action", "FREE_ACTIVATED");
    }

    // ----- Stripe Connect, payment links, booking checkout, deposits -----

    @Test
    void connectOnboardingAndRefreshNeedOnlinePayment() {
        StripeConnectController c = paymentGated(StripeConnectController.class);
        payment(() -> c.onboarding(1L, null));
        payment(() -> c.refresh(1L));
    }

    @Test
    void paymentLinksAndBookingCheckoutNeedOnlinePayment() {
        PaymentLinkController links = paymentGated(PaymentLinkController.class);
        payment(() -> links.create("5"));
        payment(() -> links.checkout(UUID.randomUUID()));
        PaymentController pay = paymentGated(PaymentController.class);
        payment(() -> pay.createCheckout("5", null, null));
        CustomerBookingController customer = gated(CustomerBookingController.class);
        payment(() -> customer.depositCheckout(auth, "5"));
    }

    // ----- admin feature flags -----

    @Test
    void recurringSeriesAreClosedByTheFlag() {
        CustomerBookingController customer = gated(CustomerBookingController.class);
        RecurringBookingCreateRequest body = mock(RecurringBookingCreateRequest.class);
        when(body.businessId()).thenReturn(3L);
        feature("recurring", () -> customer.createMyRecurringBooking(auth, body));

        BookingController salon = gated(BookingController.class);
        BookingController.BookingRequest req = mock(BookingController.BookingRequest.class);
        when(req.seriesId()).thenReturn(UUID.randomUUID());
        when(req.businessId()).thenReturn(3);
        feature("recurring", () -> salon.createBooking(req, null, null));
        BookingController.SeriesPreviewRequest preview = mock(BookingController.SeriesPreviewRequest.class);
        when(preview.businessId()).thenReturn(3);
        feature("recurring", () -> salon.previewSeries(preview));
    }

    @Test
    void groupBookingIsClosedByTheFlagButASinglePersonIsNot() {
        CustomerBookingController customer = gated(CustomerBookingController.class);
        PackageBookingCreateRequest party = mock(PackageBookingCreateRequest.class);
        when(party.partySize()).thenReturn(3);
        when(party.businessId()).thenReturn(3L);
        feature("group_booking", () -> customer.createMyPackageBooking(auth, party));

        BookingController salon = gated(BookingController.class);
        BookingController.PackageBookingRequest salonParty = mock(BookingController.PackageBookingRequest.class);
        when(salonParty.partySize()).thenReturn(2);
        when(salonParty.businessId()).thenReturn(3);
        feature("group_booking", () -> salon.createPackageBooking(salonParty, null, null));

        PublicPackageController holds = gated(PublicPackageController.class);
        PublicPackageController.PackageHoldRequest hold = mock(PublicPackageController.PackageHoldRequest.class);
        when(hold.partySize()).thenReturn(2);
        feature("group_booking", () -> holds.hold(3L, 4L, hold, null));

        PackageBookingCreateRequest solo = mock(PackageBookingCreateRequest.class);
        when(solo.partySize()).thenReturn(1);
        // one person never asks the flag: the call goes on to the (absent) service
        assertThatThrownBy(() -> customer.createMyPackageBooking(auth, solo)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void giftCardsAreClosedByTheFlag() {
        GiftCardController salon = gated(GiftCardController.class);
        IssueGiftCardRequest issue = mock(IssueGiftCardRequest.class);
        when(issue.businessId()).thenReturn(3L);
        feature("gift_cards", () -> salon.issue(issue));
        OnlineSalesCustomerController online = gated(OnlineSalesCustomerController.class);
        feature("gift_cards", () -> online.giftCardCheckout(auth, 3L, null));
    }

    @Test
    void referralMembershipsAndWaitlistFollowTheirFlags() {
        PlatformReferralController referral = gated(PlatformReferralController.class);
        feature("platform_referral", () -> referral.redeem(auth, Map.of("code", "X")));
        MembershipController memberships = gated(MembershipController.class);
        feature("memberships", () -> memberships.create(3L, Map.of()));
        feature("memberships", () -> memberships.join(auth, Map.of("membershipId", "1")));
        WaitlistController waitlist = gated(WaitlistController.class);
        WaitlistRequest req = mock(WaitlistRequest.class);
        when(req.businessId()).thenReturn(3L);
        feature("waitlist", () -> waitlist.join(auth, req));
    }
}

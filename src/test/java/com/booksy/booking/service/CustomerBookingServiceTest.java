package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.CustomerBookingCreateRequest;
import com.booksy.booking.dto.CustomerBookingRescheduleRequest;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.business.api.BusinessPolicyApi;
import com.booksy.notification.api.BookingNotificationApi;

/** #72: the logic moved out of CustomerBookingController. */
class CustomerBookingServiceTest {

    private AppointmentRepository repo;
    private JdbcTemplate jdbc;
    private SimpMessagingTemplate messaging;
    private BookingNotificationApi notifications;
    private BusinessPolicyApi businessPolicy;
    private WaitlistService waitlistService;
    private PaymentService paymentService;
    private com.booksy.platform.web.RedirectUrlValidator redirectUrlValidator;
    private CustomerBookingService svc;
    private SlotHoldService slotHolds;
    private StaffAssignmentService staffAssignment;
    private ClientService clientService;
    private com.booksy.growth.api.LoyaltyApi loyaltyApi;
    private BasketSearchService basket;
    private BasketPlanner planner;

    private static final String EMAIL = "cust@x.test";
    private final String futureDate = LocalDate.now().plusDays(7).toString();

    @BeforeEach
    void setUp() {
        repo = mock(AppointmentRepository.class);
        jdbc = mock(JdbcTemplate.class);
        messaging = mock(SimpMessagingTemplate.class);
        notifications = mock(BookingNotificationApi.class);
        businessPolicy = mock(BusinessPolicyApi.class);
        waitlistService = mock(WaitlistService.class);
        paymentService = mock(PaymentService.class);
        redirectUrlValidator = mock(com.booksy.platform.web.RedirectUrlValidator.class);
        when(redirectUrlValidator.sanitize(any(), any())).thenAnswer(i -> i.getArgument(0) != null
                ? i.getArgument(0) : i.getArgument(1));
        when(businessPolicy.cancellationFee(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(BigDecimal.ZERO);
        when(businessPolicy.depositPercent(org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(BigDecimal.ZERO);
        staffAssignment = mock(StaffAssignmentService.class);
        slotHolds = mock(SlotHoldService.class);
        clientService = mock(ClientService.class);
        loyaltyApi = mock(com.booksy.growth.api.LoyaltyApi.class);
        basket = mock(BasketSearchService.class);
        planner = mock(BasketPlanner.class);
        when(basket.planner()).thenReturn(planner);
        when(basket.expand(org.mockito.ArgumentMatchers.anyLong(), any())).thenAnswer(
                i -> ComboExpander.Expanded.plain(i.getArgument(1)));
        svc = new CustomerBookingService(repo, jdbc, messaging, notifications, businessPolicy, waitlistService,
                paymentService, mock(SavedCardService.class),
                org.mockito.Mockito.mock(com.booksy.growth.api.PlatformReferralApi.class), redirectUrlValidator, clientService,
                mock(com.booksy.growth.api.PromoApi.class), mock(com.booksy.growth.api.StoredValueApi.class),
                mock(AvailabilityCalculationService.class), loyaltyApi, slotHolds,
                mock(com.booksy.growth.api.BookingEligibilityApi.class),
                new com.booksy.platform.audit.AuditLogService(jdbc), mock(CancellationFeeService.class),
                mock(PackagePlanner.class), staffAssignment, basket);
        when(repo.save(any(Appointment.class))).thenAnswer(i -> {
            Appointment a = i.getArgument(0);
            if (a.getId() == null) {
                a.setId(99L);
            }
            return a;
        });
    }

    private CustomerBookingCreateRequest create(Integer staffId, String date, String start) {
        return new CustomerBookingCreateRequest(
                1L, 10L, staffId, "Casey", date, start, null, null, null, null, null, null, null, null, null, null, null);
    }

    /** The `services` lookup finds a 30-min service. */
    private void stubServiceFound() {
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Cut", "price", new BigDecimal("20.00"), "duration", 30));
    }

    @Test
    void aServiceWithSelfBookingOffIsRefusedByTheServer() {
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Cut", "price", new BigDecimal("20.00"), "duration", 30,
                        "is_visible", false, "is_active", true));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> svc.create(EMAIL, create(7, LocalDate.now().plusDays(3).toString(), "10:00")))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("cannot be booked online");
    }

    @Test
    void aRequiredQuestionNeedsAnAnswerAndAnswersAreSnapshotted() {
        String questions = "[{\"text\":\"Any allergies?\",\"required\":true},{\"text\":\"Photo link\",\"required\":false}]";
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> CustomerBookingService.checkedAnswers(questions, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("Any allergies?");
        String json = CustomerBookingService.checkedAnswers(questions,
                List.of(new com.booksy.booking.dto.BookingAnswer(" any allergies? ", "None")));
        assertThat(json).contains("Any allergies?").contains("None").doesNotContain("Photo link");
        assertThat(CustomerBookingService.checkedAnswers(null, null)).isNull();
    }

    private Appointment owned(String status) {
        Appointment a = new Appointment();
        a.setId(5L);
        a.setClientEmail(EMAIL);
        a.setStaffId(7);
        a.setStatus(status);
        a.setAppointmentDate(LocalDate.now().plusDays(7));
        a.setStartTime(LocalTime.of(10, 0));
        a.setEndTime(LocalTime.of(11, 0));
        return a;
    }

    @Test
    void listForCustomerExposesDepositAndPaymentState() {
        // #302: the customer app must be able to render "deposit due — pay now" (and spot
        // an enforcement-cancelled booking's deposit state) straight from the list endpoint.
        Appointment a = new Appointment();
        a.setId(5L);
        a.setBusinessId(1);
        a.setServiceId(10);
        a.setStaffId(7);
        a.setServiceName("Cut");
        a.setAppointmentDate(LocalDate.now().plusDays(7));
        a.setStartTime(LocalTime.of(10, 0));
        a.setEndTime(LocalTime.of(10, 30));
        a.setStatus("CONFIRMED");
        a.setClientEmail(EMAIL);
        a.setPaymentStatus("PENDING_DEPOSIT");
        a.setDepositAmount(new BigDecimal("5.00"));
        when(repo.findByClientEmailOrderByAppointmentDateDescStartTimeDesc(EMAIL)).thenReturn(List.of(a));

        List<Map<String, Object>> rows = svc.listForCustomer(EMAIL);

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("depositAmount", new BigDecimal("5.00"))
                .containsEntry("depositPaid", false)
                .containsEntry("paymentStatus", "PENDING_DEPOSIT");
    }

    @Test
    void createWithExplicitStaffPersistsAndBroadcasts() {
        stubServiceFound();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);

        Map<String, Object> resp = svc.create(EMAIL, create(7, futureDate, "10:00"));

        assertThat(resp).containsEntry("status", "CONFIRMED").containsKey("id");
        verify(repo).save(any(Appointment.class));
        verify(messaging, org.mockito.Mockito.atLeastOnce()).convertAndSend(contains("/topic/appointments/"), any(Object.class));
        verify(notifications).bookingConfirmed(any());
    }

    @Test
    void createFoldsSelectedAddonsIntoPriceAndDuration() {
        // #272: an addon's price/duration were never consulted anywhere in booking —
        // this is the whole increment: they must now extend the total price and the
        // derived end time, and be recorded (snapshotted) against the appointment.
        stubServiceFound();   // price 20.00, duration 30
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        when(jdbc.queryForMap(contains("FROM addons WHERE id = ? AND business_id = ?"), eq(99L), eq(1L)))
                .thenReturn(Map.of("id", 99L, "name", "Hot Towel", "price", new BigDecimal("5.00"), "duration", 10));

        CustomerBookingCreateRequest req = new CustomerBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, java.util.List.of(99L), null, null, null, null, null, null, null, null, null);

        Map<String, Object> resp = svc.create(EMAIL, req);

        assertThat(resp).containsEntry("price", new BigDecimal("25.00"));   // 20.00 + 5.00
        assertThat(resp).containsEntry("endTime", "10:40");   // 30 + 10 minutes
        verify(jdbc).update(contains("INSERT INTO appointment_addons"), any(), eq(99L), eq("Hot Towel"),
                eq(new BigDecimal("5.00")), eq(10));
    }

    @Test
    void createRejectsAnAddonFromAnotherBusiness() {
        stubServiceFound();
        when(jdbc.queryForMap(contains("FROM addons WHERE id = ? AND business_id = ?"), eq(99L), eq(1L)))
                .thenThrow(new org.springframework.dao.EmptyResultDataAccessException(1));

        CustomerBookingCreateRequest req = new CustomerBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, java.util.List.of(99L), null, null, null, null, null, null, null, null, null);

        assertThatThrownBy(() -> svc.create(EMAIL, req))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    /** Two services 10 (Cut, 30) and 11 (Color, 60) at salon 1, both bookable online. */
    private void stubCartServices() {
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), eq(10L), eq(1L)))
                .thenReturn(Map.of("name", "Cut", "price", new BigDecimal("20.00"), "duration", 30));
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), eq(11L), eq(1L)))
                .thenReturn(Map.of("name", "Color", "price", new BigDecimal("40.00"), "duration", 60));
        when(jdbc.queryForObject(contains("COALESCE(is_visible, true) FROM services"), eq(Boolean.class), any(Object[].class)))
                .thenReturn(true);
    }

    private static BasketPlanner.Segment seg(int i, long service, long staff, boolean auto, String from, String to) {
        return new BasketPlanner.Segment(i, service, staff, auto, LocalTime.parse(from), LocalTime.parse(to));
    }

    private com.booksy.booking.dto.CartBookingCreateRequest cart(com.booksy.booking.dto.CartBookingItemRequest... items) {
        return new com.booksy.booking.dto.CartBookingCreateRequest(
                1L, "Casey", futureDate, "10:00", null, java.util.List.of(items), null, null, null, null, null);
    }

    @Test
    void createCartBooksExactlyTheSlotThePlannerOffered() {
        // The apps send the slot they showed (per item master, "any" pinned to the assigned master). A parallel
        // plan (both at 10:00) used to be booked as 10:00 + 10:30 because the cart chained item 2 from item 1.
        stubCartServices();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        BasketPlanner.Plan plan = new BasketPlanner.Plan(List.of(seg(0, 10, 7, false, "10:00", "10:30"),
                seg(1, 11, 8, true, "10:00", "11:00")), LocalTime.of(10, 0), LocalTime.of(11, 0), true);
        when(planner.plan(any(), any(), eq(LocalTime.of(10, 0)), any(), eq(true))).thenReturn(Optional.of(plan));

        Map<String, Object> resp = svc.createCart(EMAIL, cart(
                new com.booksy.booking.dto.CartBookingItemRequest(10L, 7, null, null, null),
                new com.booksy.booking.dto.CartBookingItemRequest(11L, 8, null, null, true)));

        @SuppressWarnings("unchecked")
        var items = (java.util.List<Map<String, Object>>) resp.get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0)).containsEntry("startTime", "10:00").containsEntry("endTime", "10:30");
        assertThat(items.get(1)).containsEntry("startTime", "10:00").containsEntry("endTime", "11:00")
                .containsEntry("staffAutoAssigned", true);
        assertThat(items.stream().map(m -> m.get("visitId")).distinct()).hasSize(1);
        assertThat(resp).containsEntry("startTime", "10:00").containsEntry("endTime", "11:00").containsEntry("parallel", true);
        // the planner was asked with item 2 pinned to the shown master but flagged as the system's choice
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<List<BasketPlanner.Item>> asked = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(planner, org.mockito.Mockito.atLeastOnce()).plan(any(), asked.capture(), any(), any(), eq(true));
        assertThat(asked.getValue()).containsExactly(new BasketPlanner.Item(10, 7L, false), new BasketPlanner.Item(11, 8L, true));
        verify(repo, org.mockito.Mockito.times(2)).save(any(Appointment.class));
    }

    @Test
    void createCartPlansAgainUnderTheLockAndBooksOnlyAPlanThatStillHolds() {
        // Between the first plan and the staff-day locks someone took master 8: the re-plan under the lock differs,
        // nothing is saved from the stale plan, and the next attempt ("any" released) books master 9.
        stubCartServices();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        BasketPlanner.Plan stale = new BasketPlanner.Plan(List.of(seg(0, 10, 7, false, "10:00", "10:30"),
                seg(1, 11, 8, true, "10:30", "11:30")), LocalTime.of(10, 0), LocalTime.of(11, 30), false);
        BasketPlanner.Plan now = new BasketPlanner.Plan(List.of(seg(0, 10, 7, false, "10:00", "10:30"),
                seg(1, 11, 9, true, "10:30", "11:30")), LocalTime.of(10, 0), LocalTime.of(11, 30), false);
        when(planner.plan(any(), any(), any(), any(), eq(true))).thenReturn(Optional.of(stale), Optional.of(now));

        Map<String, Object> resp = svc.createCart(EMAIL, cart(
                new com.booksy.booking.dto.CartBookingItemRequest(10L, 7, null, null, null),
                new com.booksy.booking.dto.CartBookingItemRequest(11L, 8, null, null, true)));

        @SuppressWarnings("unchecked")
        var items = (java.util.List<Map<String, Object>>) resp.get("items");
        assertThat(items.get(1)).containsEntry("startTime", "10:30");
        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo, org.mockito.Mockito.times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(Appointment::getStaffId).containsExactly(7L, 9L);
    }

    @Test
    void createCartRefusesWithSlotTakenWhenTheChainNoLongerFits() {
        stubCartServices();
        when(planner.plan(any(), any(), any(), any(), eq(true))).thenReturn(Optional.empty());
        assertThatThrownBy(() -> svc.createCart(EMAIL, cart(
                new com.booksy.booking.dto.CartBookingItemRequest(10L, 7, null, null, null),
                new com.booksy.booking.dto.CartBookingItemRequest(11L, 8, null, null, null))))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        verify(repo, org.mockito.Mockito.never()).save(any(Appointment.class));
    }

    @Test
    void createCartWithAddonsStillChainsBackToBack() {
        // Add-ons are not modelled by the planner: such a cart keeps the old back-to-back path.
        stubCartServices();
        when(jdbc.queryForMap(contains("FROM addons WHERE id = ? AND business_id = ?"), eq(5L), eq(1L)))
                .thenReturn(Map.of("id", 5L, "name", "Mask", "price", new BigDecimal("5.00"), "duration", 15));
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        Map<String, Object> resp = svc.createCart(EMAIL, cart(
                new com.booksy.booking.dto.CartBookingItemRequest(10L, 7, java.util.List.of(5L)),
                new com.booksy.booking.dto.CartBookingItemRequest(11L, 8, null)));
        @SuppressWarnings("unchecked")
        var items = (java.util.List<Map<String, Object>>) resp.get("items");
        assertThat(items.get(0)).containsEntry("startTime", "10:00").containsEntry("endTime", "10:45");
        assertThat(items.get(1)).containsEntry("startTime", "10:45").containsEntry("endTime", "11:45");
        verify(planner, org.mockito.Mockito.never()).plan(any(), any(), any(), any(), eq(true));
    }

    @Test
    void createRecurringBooksTwelveWeeklyOccurrencesSharingOneSeriesId() {
        // #278: every occurrence must share one series_id and none should be skipped
        // when every slot is free.
        stubServiceFound();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);

        var req = new com.booksy.booking.dto.RecurringBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, null, null, "WEEKLY", null, null, null);

        Map<String, Object> resp = svc.createRecurring(EMAIL, req);

        @SuppressWarnings("unchecked")
        var created = (java.util.List<Map<String, Object>>) resp.get("created");
        @SuppressWarnings("unchecked")
        var skipped = (java.util.List<Map<String, Object>>) resp.get("skippedDates");
        assertThat(created).hasSize(12);
        assertThat(skipped).isEmpty();
        assertThat(created).extracting(m -> m.get("seriesId")).doesNotContainNull();
        assertThat(created.stream().map(m -> m.get("seriesId")).distinct()).hasSize(1);
        verify(repo, org.mockito.Mockito.times(12)).save(any(Appointment.class));
    }

    @Test
    void createRecurringSkipsAConflictingOccurrenceButBooksTheRest() {
        // #278: product decision — skip-and-continue, not fail-the-whole-request.
        stubServiceFound();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0); // the 3rd occurrence conflicts

        var req = new com.booksy.booking.dto.RecurringBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, null, null, "WEEKLY", null, null, null);

        Map<String, Object> resp = svc.createRecurring(EMAIL, req);

        @SuppressWarnings("unchecked")
        var created = (java.util.List<Map<String, Object>>) resp.get("created");
        @SuppressWarnings("unchecked")
        var skipped = (java.util.List<Map<String, Object>>) resp.get("skippedDates");
        assertThat(created).hasSize(11);
        assertThat(skipped).hasSize(1);
    }

    @Test
    void createRecurringFailsOutrightWhenEveryOccurrenceConflicts() {
        stubServiceFound();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(1); // every occurrence conflicts

        var req = new com.booksy.booking.dto.RecurringBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, null, null, "WEEKLY", null, null, null);

        assertThatThrownBy(() -> svc.createRecurring(EMAIL, req))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("409");
    }

    @Test
    void cancelSeriesCancelsEveryRemainingOccurrence() {
        // #278: "cancel remaining series" reuses cancel() per occurrence.
        java.util.UUID seriesId = java.util.UUID.randomUUID();
        Appointment a1 = owned("CONFIRMED");
        a1.setId(5L);
        a1.setBusinessId(1);
        Appointment a2 = owned("CONFIRMED");
        a2.setId(6L);
        a2.setBusinessId(1);
        when(repo.findRemainingInSeries(eq(seriesId), eq(EMAIL), any(LocalDate.class)))
                .thenReturn(java.util.List.of(a1, a2));
        when(repo.findById(5L)).thenReturn(Optional.of(a1));
        when(repo.findById(6L)).thenReturn(Optional.of(a2));

        Map<String, Object> resp = svc.cancelSeries(EMAIL, seriesId);

        @SuppressWarnings("unchecked")
        var cancelledIds = (java.util.List<Long>) resp.get("cancelledIds");
        assertThat(cancelledIds).containsExactlyInAnyOrder(5L, 6L);
        verify(repo, org.mockito.Mockito.times(2)).save(any(Appointment.class));
    }

    @Test
    void cancelSeriesWithNoRemainingOccurrencesIs404() {
        when(repo.findRemainingInSeries(any(), eq(EMAIL), any(LocalDate.class))).thenReturn(java.util.List.of());

        assertThatThrownBy(() -> svc.cancelSeries(EMAIL, java.util.UUID.randomUUID()))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void createComputesAndRecordsTheRequiredDeposit() {
        // #244: BusinessPolicyApi.depositPercent() must actually be consulted, and a
        // positive result recorded on the appointment + surfaced in the response. With no
        // payment provider configured the booking stays CONFIRMED and the deposit is simply
        // recorded — enforcement (checkout + auto-cancel) is covered by
        // createWithRequiredDepositAndStripeCreatesDepositCheckout below.
        stubServiceFound();   // price = 20.00
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        when(businessPolicy.depositPercent(org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new BigDecimal("25"));   // 25% of 20.00 = 5.00

        Map<String, Object> resp = svc.create(EMAIL, create(7, futureDate, "10:00"));

        assertThat(resp).containsEntry("depositAmount", new BigDecimal("5.00")).containsEntry("depositPaid", false);
        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getDepositAmount()).isEqualByComparingTo("5.00");
        // Stripe is disabled in this test (not stubbed) — recorded, never enforced. The
        // point is that it is NOT PENDING_DEPOSIT, which is what arms the auto-cancel job.
        // It used to be null; V77 gave payment_status a real default, because an unpaid
        // booking that nothing marks as pending is invisible to every query asking what is
        // still owed — that is what left salon-hub's TO BE SETTLED permanently empty.
        assertThat(saved.getValue().getPaymentStatus()).isEqualTo("PENDING");
        verify(paymentService, org.mockito.Mockito.never()).createCheckoutSession(anyLong(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void createWithRequiredDepositAndStripeCreatesDepositCheckoutAndMarksPendingDeposit() {
        // #302: the booking is auto-confirmed (slot held), but a deposit checkout must be
        // created up front and the appointment flipped to PENDING_DEPOSIT so
        // DepositEnforcementService can auto-cancel it if the client never pays.
        stubServiceFound();   // price = 20.00
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        when(businessPolicy.depositPercent(org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new BigDecimal("25"));   // 5.00 deposit
        when(paymentService.isStripeEnabled()).thenReturn(true);
        when(paymentService.createCheckoutSession(anyLong(), any(), any(), any(), any(), any(), any(), eq("deposit")))
                .thenReturn("https://checkout.stripe.com/cs_test_deposit");

        Map<String, Object> resp = svc.create(EMAIL, create(7, futureDate, "10:00"));

        assertThat(resp).containsEntry("depositAmount", new BigDecimal("5.00"))
                .containsEntry("depositCheckoutUrl", "https://checkout.stripe.com/cs_test_deposit");
        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        // booking + deposit flip + #111's hold at PENDING
        verify(repo, org.mockito.Mockito.times(3)).save(saved.capture());
        Appointment finalState = saved.getAllValues().get(saved.getAllValues().size() - 1);
        assertThat(finalState.getPaymentStatus()).isEqualTo("PENDING_DEPOSIT");
        assertThat(finalState.getDepositRequestedAt()).isNotNull();
        // #111: the booking is NOT confirmed until the deposit is paid. Auto-confirming
        // it was the old behaviour and it defeated the point of asking for a deposit —
        // the salon held a slot with no money behind it, which is the thing it was
        // trying to stop.
        assertThat(finalState.getStatus()).isEqualTo("PENDING");
    }

    @Test
    void createWithRequiredDepositButStripeDisabledSkipsEnforcement() {
        // #302 graceful degradation: no provider → no checkout URL, no PENDING_DEPOSIT,
        // no auto-cancel risk. The slot stays CONFIRMED (deposit recorded, #244).
        stubServiceFound();   // price = 20.00
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        when(businessPolicy.depositPercent(org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new BigDecimal("25"));
        when(paymentService.isStripeEnabled()).thenReturn(false);

        Map<String, Object> resp = svc.create(EMAIL, create(7, futureDate, "10:00"));

        assertThat(resp).containsEntry("depositAmount", new BigDecimal("5.00")).doesNotContainKey("depositCheckoutUrl");
        verify(paymentService, org.mockito.Mockito.never()).createCheckoutSession(anyLong(), any(), any(), any(), any(), any(), any(), any());
        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo, org.mockito.Mockito.times(1)).save(saved.capture());
        // PENDING, not PENDING_DEPOSIT: the deposit is owed but nothing arms the
        // auto-cancel job, which is the graceful degradation this test guards (V77
        // replaced the previous null with a real default).
        assertThat(saved.getValue().getPaymentStatus()).isEqualTo("PENDING");
    }

    @Test
    void createWithNoDepositPolicyRecordsZero() {
        stubServiceFound();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        // businessPolicy.depositPercent already stubbed to ZERO by default in setUp()

        Map<String, Object> resp = svc.create(EMAIL, create(7, futureDate, "10:00"));

        assertThat(resp).containsEntry("depositAmount", BigDecimal.ZERO);
        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getDepositAmount()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void createWithNoStaffAutoAssignsTheChosenOne() {
        stubServiceFound();
        when(jdbc.queryForList(contains("SELECT s.id FROM staff s"), eq(Long.class), any(Object[].class)))
                .thenReturn(new java.util.ArrayList<>(List.of(42L)));
        when(staffAssignment.rank(org.mockito.ArgumentMatchers.anyLong(), any(), any())).thenReturn(List.of(42L));
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);

        svc.create(EMAIL, create(null, futureDate, "10:00"));

        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getStaffId()).isEqualTo(42L);
    }

    @Test
    void createWithNoStaffAndNobodyAvailableIs409() {
        stubServiceFound();
        when(jdbc.queryForList(contains("SELECT s.id FROM staff s"), eq(Long.class), any(Object[].class)))
                .thenReturn(new java.util.ArrayList<>());

        assertThatThrownBy(() -> svc.create(EMAIL, create(null, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409")
                .hasMessageContaining("No staff is available");
    }

    @Test
    void createWithUnknownServiceIs400() {
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenThrow(new EmptyResultDataAccessException(1));

        assertThatThrownBy(() -> svc.create(EMAIL, create(7, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("Unknown service");
    }

    @Test
    void createOfAnOvernightServiceIs422WithAClearMessage() {
        // #263: a 90-minute service starting at 23:00 would derive an endTime of 00:30 —
        // this domain (LocalDate + LocalTime) cannot represent that, so it must be a
        // clear, honest 422, not the old generic "startTime must be before endTime" 400.
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Late Massage", "price", new BigDecimal("50.00"), "duration", 90));

        assertThatThrownBy(() -> svc.create(EMAIL, create(7, futureDate, "23:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("422")
                .hasMessageContaining("Overnight bookings");
    }

    @Test
    void createInThePastIs400() {
        stubServiceFound();
        assertThatThrownBy(() -> svc.create(EMAIL, create(7, LocalDate.now().minusDays(1).toString(), "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("past");
    }

    @Test
    void createClassBookingRequiresAnExplicitStaffId() {
        // #280: a class is a specific advertised session, not a generic slot to
        // auto-assign into — "no preference" (staffId null) must be rejected.
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Yoga", "price", new BigDecimal("15.00"), "duration", 60,
                        "is_class", true, "max_participants", 10));

        assertThatThrownBy(() -> svc.create(EMAIL, create(null, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("staffId is required");
    }

    @Test
    void createClassBookingSucceedsWhenUnderCapacityDespiteAnOverlappingSiblingRow() {
        // #280: a second participant joining the SAME session (same staff/date/
        // service/start/end) must NOT be treated as a staff conflict against the
        // first participant's row — that's the entire point of a class.
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Yoga", "price", new BigDecimal("15.00"), "duration", 60,
                        "is_class", true, "max_participants", 10));
        when(jdbc.queryForObject(contains("NOT (service_id = ? AND start_time = ? AND end_time = ?)"),
                eq(Integer.class), any(Object[].class))).thenReturn(0);
        when(jdbc.queryForObject(
                        contains(
                                "service_id = ? AND start_time = ? AND end_time = ? AND status != 'CANCELLED'"),
                        eq(Integer.class), any(Object[].class)))
                .thenReturn(3); // 3 already enrolled, capacity 10

        Map<String, Object> resp = svc.create(EMAIL, create(7, futureDate, "10:00"));

        assertThat(resp).containsEntry("status", "CONFIRMED");
        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().isClass()).isTrue();
    }

    @Test
    void createClassBookingIs409WhenFull() {
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Yoga", "price", new BigDecimal("15.00"), "duration", 60,
                        "is_class", true, "max_participants", 2));
        when(jdbc.queryForObject(contains("NOT (service_id = ? AND start_time = ? AND end_time = ?)"),
                eq(Integer.class), any(Object[].class))).thenReturn(0);
        when(jdbc.queryForObject(
                        contains(
                                "service_id = ? AND start_time = ? AND end_time = ? AND status != 'CANCELLED'"),
                        eq(Integer.class), any(Object[].class)))
                .thenReturn(2); // already at capacity

        assertThatThrownBy(() -> svc.create(EMAIL, create(7, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409")
                .hasMessageContaining("class is full");
    }

    @Test
    void createClassBookingStillBlocksAGenuineOtherConflictForThatStaff() {
        // #280: the staff member having a DIFFERENT, real overlapping appointment
        // (not a sibling of this same class session) must still block.
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Yoga", "price", new BigDecimal("15.00"), "duration", 60,
                        "is_class", true, "max_participants", 10));
        when(jdbc.queryForObject(contains("NOT (service_id = ? AND start_time = ? AND end_time = ?)"),
                eq(Integer.class), any(Object[].class))).thenReturn(1); // a real other conflict

        assertThatThrownBy(() -> svc.create(EMAIL, create(7, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409")
                .hasMessageContaining("already booked");
    }

    @Test
    void createIntoATakenSlotIs409() {
        stubServiceFound();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(1);

        assertThatThrownBy(() -> svc.create(EMAIL, create(7, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409")
                .hasMessageContaining("already booked");
    }

    @Test
    void createSucceedsWhenTheRequiredResourceHasCapacity() {
        // #282: the service requires resource type 55 (quantity 1); 0 already reserved.
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Massage", "price", new BigDecimal("20.00"), "duration", 30,
                        "resource_type_id", 55L));
        when(jdbc.queryForObject(contains("staff_id = ?"), eq(Integer.class), any(Object[].class))).thenReturn(0);
        when(jdbc.queryForObject(contains("SELECT quantity FROM resource_types"), eq(Integer.class), any(Object[].class)))
                .thenReturn(1);
        when(jdbc.queryForObject(contains("resource_type_id = ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);

        Map<String, Object> resp = svc.create(EMAIL, create(7, futureDate, "10:00"));

        assertThat(resp).containsEntry("status", "CONFIRMED");
    }

    @Test
    void createFailsWhenTheRequiredResourceIsFullyBooked() {
        // #282: quantity 1, and 1 already reserved for an overlapping window — blocked,
        // unlike #286's walk-in staff-conflict (which only warns): a physical resource
        // being double-booked is a harder constraint.
        when(jdbc.queryForMap(contains("FROM services WHERE id = ? AND business_id = ?"), any(Object[].class)))
                .thenReturn(Map.of("name", "Massage", "price", new BigDecimal("20.00"), "duration", 30,
                        "resource_type_id", 55L));
        when(jdbc.queryForObject(contains("staff_id = ?"), eq(Integer.class), any(Object[].class))).thenReturn(0);
        when(jdbc.queryForObject(contains("SELECT quantity FROM resource_types"), eq(Integer.class), any(Object[].class)))
                .thenReturn(1);
        when(jdbc.queryForObject(contains("resource_type_id = ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(1);

        assertThatThrownBy(() -> svc.create(EMAIL, create(7, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409")
                .hasMessageContaining("fully booked");
    }

    @Test
    void cancelSomeoneElsesBookingIs403() {
        Appointment other = owned("CONFIRMED");
        other.setClientEmail("someone@else.test");
        when(repo.findById(5L)).thenReturn(Optional.of(other));

        assertThatThrownBy(() -> svc.cancel(EMAIL, 5L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
    }

    @Test
    void cancelOwnConfirmedBookingSetsCancelled() {
        when(repo.findById(5L)).thenReturn(Optional.of(owned("CONFIRMED")));

        Map<String, Object> resp = svc.cancel(EMAIL, 5L);

        assertThat(resp).containsEntry("status", "CANCELLED");
        verify(notifications).bookingCancelled(any());
    }

    @Test
    void cancellingABookingTellsTheWaitlistASlotOpened() {
        // #279: a cancellation is exactly the signal a waitlisted client is waiting for.
        Appointment appt = owned("CONFIRMED");
        appt.setBusinessId(3);
        appt.setServiceId(10);
        when(repo.findById(5L)).thenReturn(Optional.of(appt));

        svc.cancel(EMAIL, 5L);

        verify(waitlistService).onSlotFreed(org.mockito.ArgumentMatchers.eq(3L), org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.eq(appt.getAppointmentDate()), any(), any());
    }

    @Test
    void cancelAlreadyCompletedBookingIs409() {
        when(repo.findById(5L)).thenReturn(Optional.of(owned("COMPLETED")));

        assertThatThrownBy(() -> svc.cancel(EMAIL, 5L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
    }

    @Test
    void lateCancellationRecordsTheFeeButStillAllowsIt() {
        // #308: BusinessPolicyApi.cancellationFee() computes the fee — cancellation
        // itself is never blocked, but the fee it returns must land on the appointment
        // and in the response so the business can see/collect it.
        when(repo.findById(5L)).thenReturn(Optional.of(owned("CONFIRMED")));
        when(businessPolicy.cancellationFee(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(new BigDecimal("25.00"));

        Map<String, Object> resp = svc.cancel(EMAIL, 5L);

        assertThat(resp).containsEntry("status", "CANCELLED").containsEntry("cancellationFee", new BigDecimal("25.00"));
        org.mockito.ArgumentCaptor<Appointment> captor = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(captor.capture());
        assertThat(captor.getValue().getCancellationFee()).isEqualByComparingTo("25.00");
    }

    @Test
    void onTimeCancellationRecordsNoFee() {
        when(repo.findById(5L)).thenReturn(Optional.of(owned("CONFIRMED")));
        // businessPolicy already stubbed to return ZERO by default in setUp()

        Map<String, Object> resp = svc.cancel(EMAIL, 5L);

        assertThat(resp).containsEntry("cancellationFee", BigDecimal.ZERO);
        org.mockito.ArgumentCaptor<Appointment> captor = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(captor.capture());
        assertThat(captor.getValue().getCancellationFee()).isNull();
    }

    @Test
    void rescheduleShiftsEndByTheSameDeltaWhenOnlyStartMoves() {
        when(repo.findById(5L)).thenReturn(Optional.of(owned("CONFIRMED")));
        when(jdbc.queryForObject(contains("id <> ?"), eq(Integer.class), any(Object[].class))).thenReturn(0);

        // original 10:00–11:00 (60 min); move start to 14:00 with no end → end 15:00
        svc.reschedule(EMAIL, 5L, new CustomerBookingRescheduleRequest(futureDate, "14:00", null));

        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getStartTime()).isEqualTo(LocalTime.of(14, 0));
        assertThat(saved.getValue().getEndTime()).isEqualTo(LocalTime.of(15, 0));
        assertThat(saved.getValue().getStatus()).isEqualTo("CONFIRMED");
        // #266: a reschedule sends a reschedule notice, not a fresh confirmation.
        verify(notifications).bookingRescheduled(any());
        verify(notifications, org.mockito.Mockito.never()).bookingConfirmed(any());
    }

    @Test
    void rescheduleSomeoneElsesBookingIs403() {
        Appointment other = owned("CONFIRMED");
        other.setClientEmail("nope@x.test");
        when(repo.findById(5L)).thenReturn(Optional.of(other));

        assertThatThrownBy(() ->
                        svc.reschedule(EMAIL, 5L, new CustomerBookingRescheduleRequest(futureDate, "14:00", null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
    }

    @Test
    void spendingMorePointsThanTheBalanceIs422AndSavesNothing() {
        stubServiceFound();
        when(clientService.resolveOrCreate(anyLong(), any(), any(), any())).thenReturn(3L);
        when(loyaltyApi.pointsBalance(1L, 3L)).thenReturn(158L);
        CustomerBookingCreateRequest req = new CustomerBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, null, null, null, null, null, null, null, null,
                null, null, 500L);

        assertThatThrownBy(() -> svc.create(EMAIL, req))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
        verify(repo, org.mockito.Mockito.never()).save(any(Appointment.class));
    }

    @Test
    void pointsWorthMoreThanThePriceAre422() {
        stubServiceFound();   // price 20.00
        when(clientService.resolveOrCreate(anyLong(), any(), any(), any())).thenReturn(3L);
        when(loyaltyApi.pointsBalance(1L, 3L)).thenReturn(5000L);
        when(loyaltyApi.pointsWorth(2500L)).thenReturn(new BigDecimal("25.00"));
        CustomerBookingCreateRequest req = new CustomerBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, null, null, null, null, null, null, null, null,
                null, null, 2500L);

        assertThatThrownBy(() -> svc.create(EMAIL, req))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("422");
    }

    @Test
    void pointsWithinTheBalanceAreReservedOnTheBookingAndShownOnTheResponse() {
        stubServiceFound();   // price 20.00
        when(clientService.resolveOrCreate(anyLong(), any(), any(), any())).thenReturn(3L);
        when(loyaltyApi.pointsBalance(1L, 3L)).thenReturn(158L);
        when(loyaltyApi.pointsWorth(158L)).thenReturn(new BigDecimal("1.58"));
        CustomerBookingCreateRequest req = new CustomerBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, null, null, null, null, null, null, null, null,
                null, null, 158L);

        Map<String, Object> resp = svc.create(EMAIL, req);

        verify(loyaltyApi).reservePointsForBooking(eq(1L), eq(3L), eq(158L), anyLong());
        verify(jdbc).update(contains("SET points_reserved = ?, points_value = ?"), eq(158L),
                eq(new BigDecimal("1.58")), anyLong());
        assertThat(resp).containsEntry("pointsUsed", 158L).containsEntry("pointsDiscount", new BigDecimal("1.58"))
                .containsEntry("priceAfterDiscount", new BigDecimal("18.42"));
    }

    @Test
    void aBookingMadeFromAHoldConsumesIt() {
        stubServiceFound();
        // The browser's own key passes through unless the customer holds a waitlist slot.
        when(slotHolds.holderKeyFor(anyLong(), any(), any())).thenAnswer(i -> i.getArgument(2));
        CustomerBookingCreateRequest req = new CustomerBookingCreateRequest(
                1L, 10L, 7, "Casey", futureDate, "10:00", null, null, null, null, null, null, null, null, null,
                "hold-1", "holder-A");

        svc.create(EMAIL, req);

        verify(slotHolds).assertNotHeldByOther(eq(1L), eq(7L), any(), any(), any(), eq("holder-A"));
        verify(slotHolds).consume("hold-1", "holder-A");
    }

    @Test
    void aBookingIntoSomeoneElsesHeldTimeIs409AndConsumesNothing() {
        stubServiceFound();
        org.mockito.Mockito.doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                SlotHoldService.BLOCKED_MESSAGE))
                .when(slotHolds).assertNotHeldByOther(anyLong(), anyLong(), any(), any(), any(), any());

        assertThatThrownBy(() -> svc.create(EMAIL, create(7, futureDate, "10:00")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("being booked by someone else");
        verify(slotHolds, org.mockito.Mockito.never()).consume(any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource(value = {"qr,qr", "web_link,web_link", "WEB_MARKETPLACE,web_marketplace",
            "hub,web", "admin,web", "x,web", "NULL,web"}, nullValues = "NULL")
    void r02OnlineBookingRecordsOnlyAllowlistedChannels(String sent, String stored) {
        stubServiceFound();
        when(jdbc.queryForObject(contains("start_time < ? AND end_time > ?"), eq(Integer.class), any(Object[].class)))
                .thenReturn(0);
        CustomerBookingCreateRequest base = create(7, futureDate, "10:00");
        CustomerBookingCreateRequest req = new CustomerBookingCreateRequest(base.businessId(), base.serviceId(),
                base.staffId(), base.clientName(), base.appointmentDate(), base.startTime(), null, null, null, null,
                null, null, null, null, null, null, null, null, null, sent, null);
        svc.create(EMAIL, req);
        org.mockito.ArgumentCaptor<Appointment> saved = org.mockito.ArgumentCaptor.forClass(Appointment.class);
        verify(repo).save(saved.capture());
        assertThat(saved.getValue().getBookingSource()).isEqualTo(stored);
    }

    @Test
    void cancelVisitCancelsEveryLiveRowWithOneNotificationAndStoresTheReason() {
        java.util.UUID visit = java.util.UUID.randomUUID();
        Appointment a = owned("CONFIRMED");
        a.setBusinessId(1);
        a.setVisitId(visit);
        Appointment b = owned("CONFIRMED");
        b.setId(6L);
        b.setBusinessId(1);
        b.setVisitId(visit);
        when(jdbc.queryForList(contains("status IN ('PENDING', 'CONFIRMED')"), eq(Long.class), any(Object[].class)))
                .thenReturn(java.util.List.of(5L, 6L));
        when(repo.findById(5L)).thenReturn(Optional.of(a));
        when(repo.findById(6L)).thenReturn(Optional.of(b));
        when(repo.findAllById(any())).thenReturn(java.util.List.of(a, b));

        Map<String, Object> resp = svc.cancelVisit(EMAIL, visit, "Xəstələndim", "Xəstələndim");

        assertThat(resp).containsEntry("status", "CANCELLED").containsEntry("visitId", visit.toString())
                .containsEntry("cancelledSegments", 2);
        assertThat(a.getStatus()).isEqualTo("CANCELLED");
        assertThat(b.getStatus()).isEqualTo("CANCELLED");
        assertThat(a.getCancelledBy()).isEqualTo("CUSTOMER");
        assertThat(a.getCancellationReason()).isEqualTo("Xəstələndim");
        assertThat(a.getCancellationNote()).isEqualTo("Xəstələndim");   // the salon reads the note
        verify(notifications, org.mockito.Mockito.times(1)).bookingCancelled(any());
    }

    @Test
    void cancelVisitOfSomeoneElsesOrAnUnknownVisitIs404() {
        when(jdbc.queryForList(contains("status IN ('PENDING', 'CONFIRMED')"), eq(Long.class), any(Object[].class)))
                .thenReturn(java.util.List.of());

        assertThatThrownBy(() -> svc.cancelVisit(EMAIL, java.util.UUID.randomUUID(), null, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void listForCustomerNumbersTheRowsOfAVisitInRunningOrderWhateverTheListOrder() {
        java.util.UUID visit = java.util.UUID.randomUUID();
        Appointment late = owned("CONFIRMED");
        late.setId(8L);
        late.setBusinessId(1);
        late.setVisitId(visit);
        late.setStartTime(LocalTime.of(11, 0));
        Appointment early = owned("CONFIRMED");
        early.setId(7L);
        early.setBusinessId(1);
        early.setVisitId(visit);
        early.setStartTime(LocalTime.of(10, 0));
        Appointment single = owned("CONFIRMED");
        single.setId(9L);
        single.setBusinessId(1);
        when(repo.findByClientEmailOrderByAppointmentDateDescStartTimeDesc(EMAIL))
                .thenReturn(List.of(late, early, single));   // the list is newest first

        List<Map<String, Object>> rows = svc.listForCustomer(EMAIL);

        Map<String, Object> rLate = rows.stream().filter(r -> visit.toString().equals(r.get("visitId"))
                && "11:00".equals(r.get("startTime"))).findFirst().orElseThrow();
        Map<String, Object> rEarly = rows.stream().filter(r -> visit.toString().equals(r.get("visitId"))
                && "10:00".equals(r.get("startTime"))).findFirst().orElseThrow();
        assertThat(rEarly).containsEntry("visitIndex", 0);
        assertThat(rLate).containsEntry("visitIndex", 1);
        assertThat(rows.stream().filter(r -> r.get("visitId") == null).findFirst().orElseThrow().get("visitIndex")).isNull();
    }
}

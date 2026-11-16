package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.notification.dto.BookingNotificationEvent;
import com.booksy.notification.model.NotificationLog;
import com.booksy.notification.repository.DeviceTokenRepository;
import com.booksy.notification.repository.NotificationLogRepository;

/** #57: BOOKING_UPDATED must not send a "Booking Confirmed" email. */
class NotificationServiceTest {

    private NotificationLogRepository logRepo;
    private NotificationSender sender;
    private DeviceTokenRepository deviceTokenRepo;
    private PushNotificationSender pushSender;
    private SmsNotificationSender smsSender;
    private org.springframework.jdbc.core.JdbcTemplate jdbc;
    private NotificationService svc;

    @BeforeEach
    void setUp() {
        logRepo = mock(NotificationLogRepository.class);
        sender = mock(NotificationSender.class);
        deviceTokenRepo = mock(DeviceTokenRepository.class);
        pushSender = mock(PushNotificationSender.class);
        smsSender = mock(SmsNotificationSender.class);
        jdbc = mock(org.springframework.jdbc.core.JdbcTemplate.class);
        when(logRepo.save(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> i.getArgument(0));
        // The booking an alert is about still exists unless a test says otherwise (review R-2).
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("SELECT status FROM appointments"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of("CONFIRMED"));
        when(deviceTokenRepo.findByOwnerEmailAndActiveTrue(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.List.of());
        var messageSource = new org.springframework.context.support.ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding("UTF-8");
        svc = new NotificationService(new EmailTemplateService(messageSource), logRepo, sender, deviceTokenRepo,
                pushSender, messageSource, smsSender, jdbc, new NotificationSettingsService(jdbc));
        ReflectionTestUtils.setField(svc, "emailEnabled", false); // log-only path — no real SMTP
    }

    private BookingNotificationEvent event(String type) {
        return new BookingNotificationEvent(1L, type, "c@x.test", "Casey", "555",
                "Haircut", "Alex", "Salon", "2026-01-15", "10:00", "11:00", new BigDecimal("30.00"), "en");
    }

    private NotificationLog sendAndCapture(String type) {
        svc.sendBookingNotification(event(type));
        ArgumentCaptor<NotificationLog> cap = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepo, org.mockito.Mockito.atLeastOnce()).save(cap.capture());
        return cap.getValue();
    }

    @Test
    @DisplayName("BOOKING_UPDATED uses the 'Booking Updated' template, not 'Confirmed'")
    void updatedUsesUpdatedTemplate() {
        NotificationLog log = sendAndCapture("BOOKING_UPDATED");
        assertThat(log.getSubject()).startsWith("Booking Updated");
        assertThat(log.getBody()).contains("has been updated");
        assertThat(log.getBody()).doesNotContain("has been confirmed!");
    }

    @Test
    @DisplayName("an unknown event type does NOT send a confirmation")
    void unknownTypeIsNotAConfirmation() {
        NotificationLog log = sendAndCapture("BOOKING_WEIRD");
        assertThat(log.getSubject()).doesNotStartWith("Booking Confirmed");
    }

    @Test
    @DisplayName("BOOKING_CONFIRMED / BOOKING_CANCELLED still use their own templates")
    void knownTypesUnchanged() {
        assertThat(sendAndCapture("BOOKING_CONFIRMED").getSubject()).startsWith("Booking Confirmed");
        assertThat(sendAndCapture("BOOKING_CANCELLED").getSubject()).startsWith("Booking Cancelled");
    }

    @Test
    @DisplayName("#266: BOOKING_RESCHEDULED uses its own template, not 'Confirmed'")
    void rescheduledUsesRescheduledTemplate() {
        NotificationLog log = sendAndCapture("BOOKING_RESCHEDULED");
        assertThat(log.getSubject()).startsWith("Booking Rescheduled");
        assertThat(log.getBody()).contains("has been rescheduled");
        assertThat(log.getBody()).doesNotContain("has been confirmed!");
    }

    @Test
    @DisplayName("#246: amounts render as a currency code, not a hardcoded $")
    void amountUsesCurrencyCodeNotDollar() {
        NotificationLog log = sendAndCapture("BOOKING_CONFIRMED");
        assertThat(log.getBody()).contains("30.00 USD").doesNotContain("$30.00");
    }

    private void visitOf(String... statuses) {
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("SELECT visit_id::text"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenReturn(java.util.List.of("11111111-2222-3333-4444-555555555555"));
        java.util.List<java.util.Map<String, Object>> rows = new java.util.ArrayList<>();
        for (int i = 0; i < statuses.length; i++) {
            rows.add(java.util.Map.of("service_name", "S" + i, "start_time", java.sql.Time.valueOf((10 + i) + ":00:00"),
                    "end_time", java.sql.Time.valueOf((11 + i) + ":00:00"), "price", new BigDecimal("10.00"),
                    "status", statuses[i]));
        }
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("WHERE visit_id = ?::uuid"),
                org.mockito.ArgumentMatchers.any(Object[].class))).thenReturn(rows);
        ReflectionTestUtils.setField(svc, "visitSettleMs", 0L);
    }

    @Test
    @DisplayName("H-01: a multi-service visit gets one confirmation listing every service")
    void visitConfirmationIsOneEmailForAllServices() {
        visitOf("CONFIRMED", "CONFIRMED");
        NotificationLog log = sendAndCapture("BOOKING_CONFIRMED");
        assertThat(log.getBody()).contains("S0").contains("S1");
    }

    @Test
    @DisplayName("H-01: no confirmation for a visit that was rolled back before it went out")
    void rolledBackVisitGetsNoConfirmation() {
        visitOf("CANCELLED", "CANCELLED");
        svc.sendBookingNotification(event("BOOKING_CONFIRMED"));
        verify(logRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("#210: with email enabled the row is persisted PENDING and handed to the async sender")
    void enabledPathQueuesInsteadOfBlocking() {
        ReflectionTestUtils.setField(svc, "emailEnabled", true);
        when(logRepo.save(org.mockito.ArgumentMatchers.any())).thenAnswer(i -> {
            NotificationLog e = i.getArgument(0);
            e.setId(77L);
            return e;
        });

        svc.sendBookingNotification(event("BOOKING_CONFIRMED"));

        ArgumentCaptor<NotificationLog> cap = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepo).save(cap.capture());
        assertThat(cap.getValue().getStatus()).isEqualTo("PENDING");
        verify(sender).deliver(77L);
    }

    @Test
    @DisplayName("#212: retryFailedDeliveries re-hands eligible FAILED rows to the sender")
    void retryReDeliversFailedRows() {
        ReflectionTestUtils.setField(svc, "emailEnabled", true);
        ReflectionTestUtils.setField(svc, "retryMaxAttempts", 5);
        ReflectionTestUtils.setField(svc, "retryMaxAgeHours", 24);
        NotificationLog failed = new NotificationLog();
        failed.setId(9L);
        failed.setStatus("FAILED");
        when(logRepo.findByStatusAndAttemptsLessThanAndCreatedAtAfter(
                org.mockito.ArgumentMatchers.eq("FAILED"), org.mockito.ArgumentMatchers.eq(5),
                org.mockito.ArgumentMatchers.any())).thenReturn(java.util.List.of(failed));

        svc.retryFailedDeliveries();

        verify(sender).deliver(9L);
    }

    @Test
    @DisplayName("#287: SMS fires for a booking event when the client has a phone and no opt-out")
    void smsFiresWhenNoOptOutIsRecorded() {
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("allow_sms_notifications"),
                org.mockito.ArgumentMatchers.eq(Boolean.class), org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenReturn(null); // no client record / no stored preference — defaults to allowed

        svc.sendBookingNotification(event("BOOKING_CONFIRMED"));

        verify(smsSender).send(org.mockito.ArgumentMatchers.eq("555"), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @DisplayName("#287: SMS is suppressed when the client has explicitly opted out")
    void smsSuppressedOnOptOut() {
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("allow_sms_notifications"),
                org.mockito.ArgumentMatchers.eq(Boolean.class), org.mockito.ArgumentMatchers.any(Object[].class)))
                .thenReturn(false);

        svc.sendBookingNotification(event("BOOKING_CONFIRMED"));

        verify(smsSender, org.mockito.Mockito.never()).send(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    private com.booksy.notification.api.SalonBookingAlert salonAlert(String kind) {
        return new com.booksy.notification.api.SalonBookingAlert(7L, 3L, kind, "Casey", "Haircut", 9L,
                java.time.LocalDate.of(2026, 1, 15), java.time.LocalTime.of(10, 0), java.time.LocalTime.of(11, 0),
                new BigDecimal("30.00"), null);
    }

    @Test
    @DisplayName("LR-01: a customer's booking emails the owner and the booked staff member once each")
    void salonAlertGoesToOwnerAndStaff() {
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("owner_id"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of("Owner@Salon.test"));
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("FROM staff"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.List.of("stylist@salon.test"));
        svc.sendSalonAlert(salonAlert("NEW"));
        ArgumentCaptor<NotificationLog> cap = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepo, org.mockito.Mockito.times(2)).save(cap.capture());
        assertThat(cap.getAllValues()).extracting(NotificationLog::getRecipientEmail)
                .containsExactly("owner@salon.test", "stylist@salon.test");
        assertThat(cap.getAllValues()).allSatisfy(l -> {
            assertThat(l.getType()).isEqualTo("SALON_NEW");
            assertThat(l.getSubject()).startsWith("New booking: Casey · Haircut");
            // No SalonSlugs in this hand-built service: the panel link falls back to the hub front door,
            // never to a numeric id (SalonOnboardingEmailTemplateTest covers the keyed link).
            assertThat(l.getBody()).contains("https://business.getbooqi.tech/").doesNotContain("/manage/3");
        });
    }

    private void ownerEmail() {
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("owner_id"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of("owner@salon.test"));
    }

    private void inVisit() {
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("SELECT visit_id::text"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of("11111111-2222-3333-4444-555555555555"));
        ReflectionTestUtils.setField(svc, "visitSettleMs", 0L);
    }

    @Test
    @DisplayName("review R-2: no 'new booking' email for a booking deleted before the alert ran")
    void salonNewAlertSkipsADeletedBooking() {
        ownerEmail();
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("SELECT status FROM appointments"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of());
        svc.sendSalonAlert(salonAlert("NEW"));
        verify(logRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("review R-2: no 'new booking' email for a web cart rolled back (rows gone)")
    void salonNewAlertSkipsARolledBackVisit() {
        ownerEmail();
        inVisit();
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("WHERE visit_id = ?::uuid"),
                org.mockito.ArgumentMatchers.<Object[]>any())).thenReturn(java.util.List.of());
        svc.sendSalonAlert(salonAlert("NEW"));
        verify(logRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("review R-4: visit rows unreadable — the salon still hears about this booking")
    void salonAlertFallsBackWhenVisitRowsFail() {
        ownerEmail();
        inVisit();
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("WHERE visit_id = ?::uuid"),
                org.mockito.ArgumentMatchers.<Object[]>any())).thenThrow(new RuntimeException("db down"));
        svc.sendSalonAlert(salonAlert("NEW"));
        verify(logRepo).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("review R-3: a later, separate cancellation in the same visit is told to the salon")
    void secondSeparateCancellationInAVisitIsSent() {
        ownerEmail();
        inVisit();
        // An earlier SALON_CANCELLED for the visit exists (per-visit check would say "told")...
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("n.type = ? AND"),
                org.mockito.ArgumentMatchers.eq(Long.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(1L);
        // ...but none after THIS booking was cancelled.
        when(jdbc.queryForObject(org.mockito.ArgumentMatchers.contains("COALESCE(me.cancelled_at"),
                org.mockito.ArgumentMatchers.eq(Long.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(0L);
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("WHERE visit_id = ?::uuid"),
                org.mockito.ArgumentMatchers.<Object[]>any())).thenReturn(java.util.List.of(
                        java.util.Map.of("service_name", "Cut", "start_time", java.sql.Time.valueOf("10:00:00"),
                                "end_time", java.sql.Time.valueOf("11:00:00"), "price", new BigDecimal("10.00"),
                                "status", "CONFIRMED"),
                        java.util.Map.of("service_name", "Colour", "start_time", java.sql.Time.valueOf("11:00:00"),
                                "end_time", java.sql.Time.valueOf("12:00:00"), "price", new BigDecimal("20.00"),
                                "status", "CANCELLED")));
        svc.sendSalonAlert(salonAlert("CANCELLED"));
        verify(logRepo).save(org.mockito.ArgumentMatchers.any());
    }

    @Test
    @DisplayName("LR-01: the staff member's address is not emailed twice when it is the owner's")
    void salonAlertOwnerIsStaff() {
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("owner_id"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of("owner@salon.test"));
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("FROM staff"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.List.of("OWNER@salon.test"));
        svc.sendSalonAlert(salonAlert("CANCELLED"));
        ArgumentCaptor<NotificationLog> cap = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepo, org.mockito.Mockito.times(1)).save(cap.capture());
        assertThat(cap.getValue().getSubject()).startsWith("Booking cancelled:");
    }

    @Test
    @DisplayName("LR-01: a salon that switched booking alerts off gets none")
    void salonAlertRespectsSettings() {
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("salon_alerts"),
                org.mockito.ArgumentMatchers.eq(Boolean.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of(false));
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("owner_id"),
                org.mockito.ArgumentMatchers.eq(String.class), org.mockito.ArgumentMatchers.<Object[]>any()))
                .thenReturn(java.util.List.of("owner@salon.test"));
        svc.sendSalonAlert(salonAlert("NEW"));
        verify(logRepo, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }
}

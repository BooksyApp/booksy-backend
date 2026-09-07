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
}

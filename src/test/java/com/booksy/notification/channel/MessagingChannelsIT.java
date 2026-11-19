package com.booksy.notification.channel;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.notification.dto.BookingNotificationEvent;

/** The test sink end to end: balance per segment, STOP, outbox, reminder channel fallback and dedupe. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class MessagingChannelsIT {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    static final long SALON = 9280L;

    @Autowired JdbcTemplate jdbc;
    @Autowired SmsGateway sms;
    @Autowired WhatsAppGateway whatsapp;
    @Autowired ReminderRouter router;
    @Autowired MessagingSettings settings;

    @BeforeEach
    void setUp() {
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon', 'ACTIVE') ON CONFLICT (id) DO NOTHING", SALON);
        jdbc.update("UPDATE platform_settings SET value = 'test' WHERE key IN ('sms.provider','whatsapp.provider')");
        settings.invalidate();
        jdbc.update("DELETE FROM message_outbox");
        jdbc.update("DELETE FROM sms_opt_outs");
        jdbc.update("DELETE FROM reminder_deliveries");
        jdbc.update("DELETE FROM business_notification_settings WHERE business_id = ?", SALON);
        jdbc.update("INSERT INTO message_balances (business_id, channel, balance) VALUES (?, 'SMS', 10) "
                + "ON CONFLICT (business_id, channel) DO UPDATE SET balance = 10", SALON);
        jdbc.update("INSERT INTO message_balances (business_id, channel, balance) VALUES (?, 'WHATSAPP', 5) "
                + "ON CONFLICT (business_id, channel) DO UPDATE SET balance = 5", SALON);
    }

    private int balance(String channel) {
        return jdbc.queryForObject("SELECT balance FROM message_balances WHERE business_id = ? AND channel = ?", Integer.class, SALON, channel);
    }

    @Test
    void smsDebitsOnePerSegmentAndRecordsInTheOutbox() {
        var r = sms.send(SALON, "TEST", "0501234567", "ə".repeat(100), null);   // UCS-2, 100 chars = 2 segments
        assertThat(r.sent()).isTrue();
        assertThat(r.segments()).isEqualTo(2);
        assertThat(balance("SMS")).isEqualTo(8);
        var row = jdbc.queryForMap("SELECT provider, recipient, segments, encoding, status FROM message_outbox");
        assertThat(row.get("provider")).isEqualTo("test");
        assertThat(row.get("recipient")).isEqualTo("994501234567");
        assertThat(row.get("encoding")).isEqualTo("UCS2");
        assertThat(row.get("status")).isEqualTo("SENT");
    }

    @Test
    void emptyBalanceBlocksAndIsRecordedWithoutGoingNegative() {
        jdbc.update("UPDATE message_balances SET balance = 1 WHERE business_id = ? AND channel = 'SMS'", SALON);
        var r = sms.send(SALON, "TEST", "0501234567", "ə".repeat(100), null);
        assertThat(r.outcome()).isEqualTo(SmsGateway.Outcome.NO_BALANCE);
        assertThat(balance("SMS")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM message_outbox", String.class)).isEqualTo("BLOCKED");
    }

    @Test
    void stopReplyBlocksFurtherSmsAndWithdrawsClientConsent() {
        jdbc.update("INSERT INTO clients (business_id, first_name, phone, allow_sms_notifications) VALUES (?, 'Ayla', '0501234567', TRUE)", SALON);
        assertThat(sms.optOut("+994501234567", "STOP")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT allow_sms_notifications FROM clients WHERE phone = '0501234567'", Boolean.class)).isFalse();
        var r = sms.send(SALON, "TEST", "050 123 45 67", "hello", null);
        assertThat(r.outcome()).isEqualTo(SmsGateway.Outcome.OPTED_OUT);
        assertThat(balance("SMS")).isEqualTo(10);
        sms.optIn("0501234567");
        assertThat(sms.send(SALON, "TEST", "0501234567", "hello", null).sent()).isTrue();
    }

    @Test
    void offProviderNeverSends() {
        jdbc.update("UPDATE platform_settings SET value = 'off' WHERE key = 'sms.provider'");
        settings.invalidate();
        assertThat(sms.send(SALON, "TEST", "0501234567", "hello", null).outcome()).isEqualTo(SmsGateway.Outcome.NOT_CONFIGURED);
        assertThat(balance("SMS")).isEqualTo(10);
    }

    private BookingNotificationEvent reminder(long booking, String email, String phone) {
        return new BookingNotificationEvent(booking, "BOOKING_REMINDER", email, "Ayla Aliyeva", phone, "Haircut", null, "Salon",
                "2026-12-01", "14:30", "15:30", null, "az", null);
    }

    @Test
    void reminderFallsThroughToSmsWhenPushHasNoDeviceAndWhatsappIsOff() {
        jdbc.update("INSERT INTO business_notification_settings (business_id, sms_enabled, push_enabled, whatsapp_enabled) VALUES (?, TRUE, TRUE, FALSE)", SALON);
        var out = router.route(reminder(1L, "ayla@example.test", "0501234567"), SALON, "t", "b");
        assertThat(out.chosen()).isEqualTo("sms");
        List<String> rows = jdbc.queryForList("SELECT channel || ':' || status || ':' || COALESCE(reason,'') FROM reminder_deliveries ORDER BY id", String.class);
        assertThat(rows).containsExactly("push:SKIPPED:not_subscribed", "whatsapp:SKIPPED:salon_off", "sms:SENT:");
        assertThat(balance("SMS")).isLessThan(10);
        // one reminder only: the same booking is not reminded again
        assertThat(router.route(reminder(1L, "ayla@example.test", "0501234567"), SALON, "t", "b").duplicate()).isTrue();
    }

    @Test
    void whatsappFirstWhenSalonOrdersItAndOptedInThenEmailWhenNothingElseWorks() {
        jdbc.update("INSERT INTO business_notification_settings (business_id, whatsapp_enabled, sms_enabled, channel_order) VALUES (?, TRUE, TRUE, 'whatsapp,sms,email')", SALON);
        assertThat(router.route(reminder(2L, "a@example.test", "0501234567"), SALON, "t", "b").chosen()).isEqualTo("whatsapp");
        assertThat(balance("WHATSAPP")).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT template_name FROM message_outbox WHERE channel = 'WHATSAPP'", String.class)).isEqualTo("booking_reminder");

        // no phone: both phone channels are skipped, email takes it
        assertThat(router.route(reminder(3L, "b@example.test", null), SALON, "t", "b").chosen()).isEqualTo("email");
        // consent withdrawn for WhatsApp and SMS
        jdbc.update("INSERT INTO clients (business_id, first_name, email, phone, allow_sms_notifications, allow_whatsapp_notifications) VALUES (?, 'C', 'c@example.test', '0507654321', FALSE, FALSE)", SALON);
        assertThat(router.route(reminder(4L, "c@example.test", "0507654321"), SALON, "t", "b").chosen()).isEqualTo("email");
        assertThat(jdbc.queryForList("SELECT reason FROM reminder_deliveries WHERE booking_id = 4 AND status = 'SKIPPED' ORDER BY id", String.class))
                .containsExactly("no_consent", "no_consent");
    }
}

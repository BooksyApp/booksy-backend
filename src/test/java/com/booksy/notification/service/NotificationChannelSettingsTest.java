package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** The salon's own SMS / push switches, and the sender identity its emails go out under. */
class NotificationChannelSettingsTest {

    private JdbcTemplate jdbc;
    private NotificationSettingsService settings;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        settings = new NotificationSettingsService(jdbc);
    }

    @Test
    void channelOffWhenTheSalonSwitchedItOff() {
        when(jdbc.queryForList(contains("sms_enabled"), eq(Boolean.class), anyLong())).thenReturn(List.of(false));
        when(jdbc.queryForList(contains("push_enabled"), eq(Boolean.class), anyLong())).thenReturn(List.of(true));
        assertThat(settings.isChannelEnabled(1L, "sms")).isFalse();
        assertThat(settings.isChannelEnabled(1L, "push")).isTrue();
    }

    @Test
    void salonThatNeverSavedKeepsTheOldBehaviour() {
        when(jdbc.queryForList(contains("sms_enabled"), eq(Boolean.class), anyLong())).thenReturn(List.of());
        assertThat(settings.isChannelEnabled(1L, "sms")).isTrue();
    }

    @Test
    void lookupFailureDoesNotSilenceTheChannel() {
        when(jdbc.queryForList(contains("push_enabled"), eq(Boolean.class), anyLong()))
                .thenThrow(new RuntimeException("db down"));
        assertThat(settings.isChannelEnabled(1L, "push")).isTrue();
    }

    @Test
    void senderNameDefaultsToTheSalonViaBooqiAndReplyToMustBeAnEmail() {
        var d = NotificationSettingsService.identityOf("Glow Studio", null, "not-an-email");
        assertThat(d.displayName()).isEqualTo("Glow Studio via booqi");
        assertThat(d.replyTo()).isNull();

        var own = NotificationSettingsService.identityOf("Glow Studio", "Glow\r\nBcc: x@y.z", " hello@glow.example ");
        assertThat(own.displayName()).doesNotContain("\n").doesNotContain("\r");
        assertThat(own.replyTo()).isEqualTo("hello@glow.example");
    }
}

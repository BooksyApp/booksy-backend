package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

/** Review R-9: a PUT that omits a field keeps its saved value instead of resetting it. */
class NotificationSettingsPartialSaveTest {

    @Test
    void omittedFieldsKeepTheirSavedValues() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Map<String, Object> saved = new HashMap<>();
        saved.put("salon_alerts", false);
        saved.put("sms_enabled", true);
        saved.put("email_reminder", false);
        saved.put("reminder_hours_before", 48);
        saved.put("sender_name", "Studio");
        when(jdbc.queryForList(contains("SELECT * FROM business_notification_settings"), eq(1L)))
                .thenReturn(List.of(saved));

        new NotificationSettingsService(jdbc).save(1L, Map.of("emailConfirmation", false));

        ArgumentCaptor<Object> args = ArgumentCaptor.forClass(Object.class);
        verify(jdbc).update(anyString(), args.capture(), args.capture(), args.capture(), args.capture(),
                args.capture(), args.capture(), args.capture(), args.capture(), args.capture(), args.capture(),
                args.capture(), args.capture(), args.capture(), args.capture(), args.capture(), args.capture());
        List<Object> v = args.getAllValues();
        assertThat(v.get(1)).isEqualTo(false); // emailConfirmation: sent
        assertThat(v.get(2)).isEqualTo(false); // emailReminder: kept
        assertThat(v.get(7)).isEqualTo(48);    // reminder hours: kept
        assertThat(v.get(8)).isEqualTo(false); // SMS: a salon cannot hold a channel switch any more, stored value is ignored
        assertThat(v.get(10)).isEqualTo("Studio");
        assertThat(v.get(12)).isEqualTo(false); // salonAlerts: kept (was reset to true)
        assertThat(v.get(13)).isEqualTo(false); // WhatsApp: off unless chosen
        assertThat(v.get(14)).isEqualTo("push,whatsapp,sms,email"); // channel order: default kept
        assertThat(v.get(15)).isEqualTo(false); // AI receptionist: off unless chosen
    }
}

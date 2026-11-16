package com.booksy.business.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.notification.api.PlatformMessageApi;

/** LR-16: welcome once, reminder once and only when the salon is still not bookable. */
class SalonOnboardingEmailsTest {

    private JdbcTemplate jdbc;
    private BusinessService businesses;
    private PlatformMessageApi messages;
    private SalonOnboardingEmails job;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        businesses = mock(BusinessService.class);
        messages = mock(PlatformMessageApi.class);
        job = new SalonOnboardingEmails(jdbc, businesses, messages);
        when(jdbc.queryForList(contains("JOIN users"), anyLong()))
                .thenReturn(List.of(Map.of("name", "Studio", "email", "owner@x.test")));
    }

    @Test
    void welcomeGoesToEveryClaimedSalonWithWhatIsMissing() {
        when(jdbc.queryForList(contains("onboarding_welcome_sent_at = NOW()"), eq(Long.class))).thenReturn(List.of(7L));
        when(businesses.readiness(7L)).thenReturn(Map.of("bookable", false, "missing", List.of("services", "hours")));
        job.sendWelcomes();
        verify(messages).sendSalonOnboarding("owner@x.test", 7L, "Studio", false, List.of("services", "hours"));
    }

    @Test
    void reminderSkipsABookableSalon() {
        when(jdbc.queryForList(contains("onboarding_reminder_sent_at IS NULL"), eq(Long.class))).thenReturn(List.of(7L));
        when(businesses.readiness(7L)).thenReturn(Map.of("bookable", true, "missing", List.of()));
        job.sendReminders();
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(messages, never()).sendSalonOnboarding(any(), any(), any(), anyBoolean(), any());
    }

    @Test
    void reminderIsSentOnlyWhenThisRunClaimsIt() {
        when(jdbc.queryForList(contains("onboarding_reminder_sent_at IS NULL"), eq(Long.class))).thenReturn(List.of(7L, 8L));
        when(businesses.readiness(anyLong())).thenReturn(Map.of("bookable", false, "missing", List.of("staff")));
        when(jdbc.update(contains("onboarding_reminder_sent_at = NOW()"), eq(7L))).thenReturn(1);
        when(jdbc.update(contains("onboarding_reminder_sent_at = NOW()"), eq(8L))).thenReturn(0); // already sent
        job.sendReminders();
        verify(messages).sendSalonOnboarding("owner@x.test", 7L, "Studio", true, List.of("staff"));
        verify(messages, never()).sendSalonOnboarding(any(), eq(8L), any(), anyBoolean(), any());
    }

    @Test
    void existingSalonsAreMarkedAsAlreadyEmailedAtRollout() throws Exception { // LR-16 / V139
        String sql;
        try (var in = getClass().getResourceAsStream(
                "/db/migration/V139__onboarding_emails_skip_existing_salons.sql")) {
            sql = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        String body = sql.replaceAll("(?m)^--.*$", "").toLowerCase();
        // Every existing row, both emails, without overwriting a real send time.
        org.assertj.core.api.Assertions.assertThat(body)
                .contains("update businesses")
                .contains("onboarding_welcome_sent_at  = coalesce(onboarding_welcome_sent_at, now())")
                .contains("onboarding_reminder_sent_at = coalesce(onboarding_reminder_sent_at, now())")
                .doesNotContain("where");
    }

    @Test
    void theSweepOnlyPicksSalonsWhoseEmailWasNeverMarked() {
        job.sendWelcomes();
        job.sendReminders();
        verify(jdbc).queryForList(contains("WHERE onboarding_welcome_sent_at IS NULL"), eq(Long.class));
        verify(jdbc).queryForList(contains("AND onboarding_reminder_sent_at IS NULL"), eq(Long.class));
    }
}

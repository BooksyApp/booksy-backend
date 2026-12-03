package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.booksy.notification.service.NotificationChannelPolicy.Audience;
import com.booksy.notification.service.NotificationChannelPolicy.Channel;

/** One channel decision: push for people with the app, email otherwise, SMS and WhatsApp never (until the admin says so). */
class NotificationChannelPolicyTest {

    private static final Set<Channel> EMAIL_PUSH = EnumSet.of(Channel.EMAIL, Channel.PUSH);

    @Test
    void pushWhenThePersonHasTheApp() {
        assertThat(NotificationChannelPolicy.choose(EMAIL_PUSH, true, false)).isEqualTo(Channel.PUSH);
    }

    @Test
    void emailWhenThereIsNoDevice() {
        assertThat(NotificationChannelPolicy.choose(EMAIL_PUSH, false, false)).isEqualTo(Channel.EMAIL);
    }

    @Test
    void emailWhenTheAdminClosedPushForTheSalon() {
        assertThat(NotificationChannelPolicy.choose(EnumSet.of(Channel.EMAIL), true, false)).isEqualTo(Channel.EMAIL);
    }

    @Test
    void nothingWhenNeitherChannelIsOpenAndSmsIsNeverTheFallback() {
        assertThat(NotificationChannelPolicy.choose(EnumSet.noneOf(Channel.class), true, false)).isNull();
        assertThat(NotificationChannelPolicy.choose(EnumSet.of(Channel.SMS, Channel.WHATSAPP), false, false)).isNull();
    }

    @Test
    void securityAndOnboardingKindsAreAlwaysEmail() {
        for (String t : List.of("PASSWORD_RESET", "OTP", "VERIFICATION", "STAFF_INVITE", "ASSISTED_SALON_INVITE",
                "ANDROID_TESTER", "ACCOUNT_SECURITY", "LEGAL")) {
            assertThat(NotificationChannelPolicy.isAlwaysEmail(t)).as(t).isTrue();
            assertThat(NotificationChannelPolicy.choose(EMAIL_PUSH, true, true)).isEqualTo(Channel.EMAIL);
        }
        assertThat(NotificationChannelPolicy.isAlwaysEmail("BOOKING_CONFIRMED")).isFalse();
        assertThat(NotificationChannelPolicy.isAlwaysEmail(null)).isFalse();
    }

    @Test
    void overrideNarrowsButNeverWidens() {
        assertThat(NotificationChannelPolicy.intersect(EMAIL_PUSH, new boolean[] {false, true})).containsExactly(Channel.EMAIL);
        assertThat(NotificationChannelPolicy.intersect(EMAIL_PUSH, new boolean[] {true, false})).containsExactly(Channel.PUSH);
        assertThat(NotificationChannelPolicy.intersect(EMAIL_PUSH, null)).containsExactlyInAnyOrder(Channel.EMAIL, Channel.PUSH);
    }

    @Test
    @SuppressWarnings("unchecked")
    void smsAndWhatsappAreOffUnlessThePlatformSwitchesAreTrue() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("platform_settings"), eq(String.class), anyString())).thenReturn(List.of("false"));
        NotificationChannelPolicy p = new NotificationChannelPolicy(jdbc);
        assertThat(p.platformChannels()).containsExactlyInAnyOrder(Channel.EMAIL, Channel.PUSH);
        assertThat(p.smsAllowed(1L)).isFalse();

        when(jdbc.queryForList(contains("platform_settings"), eq(String.class), eq("notify.sms_enabled"))).thenReturn(List.of("true"));
        p.invalidate();
        assertThat(p.platformChannels()).contains(Channel.SMS).doesNotContain(Channel.WHATSAPP);
    }

    @Test
    @SuppressWarnings("unchecked")
    void resolveUsesTheDeviceAndTheSalonOverride() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("platform_settings"), eq(String.class), anyString())).thenReturn(List.of("false"));
        when(jdbc.queryForObject(contains("device_tokens"), eq(Integer.class), anyString())).thenReturn(1);
        when(jdbc.query(contains("channel_overrides"), any(RowMapper.class), eq(7L))).thenReturn(List.of(new boolean[] {false, true}));
        NotificationChannelPolicy p = new NotificationChannelPolicy(jdbc);

        assertThat(p.resolve(null, "a@b.az", Audience.CUSTOMER, "BOOKING_CONFIRMED")).isEqualTo(Channel.PUSH);
        assertThat(p.resolve(7L, "a@b.az", Audience.CUSTOMER, "BOOKING_CONFIRMED")).isEqualTo(Channel.EMAIL);   // admin closed push
        assertThat(p.resolve(null, "a@b.az", Audience.CUSTOMER, "PASSWORD_RESET")).isEqualTo(Channel.EMAIL);    // always email
        when(jdbc.queryForObject(contains("device_tokens"), eq(Integer.class), anyString())).thenReturn(0);
        assertThat(p.resolve(null, "a@b.az", Audience.CUSTOMER, "BOOKING_CONFIRMED")).isEqualTo(Channel.EMAIL);
    }

    @Test
    void salonCannotSwitchChannelsThroughTheSettingsApi() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("SELECT * FROM business_notification_settings"), eq(1L)))
                .thenReturn(List.of(Map.of("sms_enabled", false)));
        NotificationSettingsService svc = new NotificationSettingsService(jdbc);
        Map<String, Object> out = svc.save(1L, Map.of("smsEnabled", true, "whatsappEnabled", true, "pushEnabled", true,
                "channelOrder", "sms,email"));
        assertThat(out.get("smsEnabled")).isEqualTo(false);
        assertThat(out.get("whatsappEnabled")).isEqualTo(false);
        assertThat(out.get("channelsManagedByAdmin")).isEqualTo(true);
        assertThat(out.get("effectiveChannels")).isEqualTo(List.of("EMAIL", "PUSH"));
    }
}

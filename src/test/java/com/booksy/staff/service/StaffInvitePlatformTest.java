package com.booksy.staff.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.auth.api.StaffAccountApi;
import com.booksy.growth.api.AndroidTesterApi;
import com.booksy.notification.api.PlatformMessageApi;

class StaffInvitePlatformTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformMessageApi messages = mock(PlatformMessageApi.class);
    private final AndroidTesterApi testers = mock(AndroidTesterApi.class);

    private StaffInviteService service(String storedPlatform) {
        StaffInviteService s = new StaffInviteService(jdbc, messages, mock(StaffAccountApi.class));
        ReflectionTestUtils.setField(s, "androidTesters", testers);
        ReflectionTestUtils.setField(s, "ttlDays", 7);
        ReflectionTestUtils.setField(s, "hubUrl", "http://hub.test");
        Map<String, Object> row = new java.util.HashMap<>();
        row.put("id", 5L);
        row.put("business_id", 1L);
        row.put("name", "Nigar");
        row.put("email", "n@example.test");
        row.put("user_id", null);
        row.put("platform", storedPlatform);
        row.put("salon_name", "Studio");
        when(jdbc.queryForList(anyString(), anyLong())).thenReturn(List.of(row));
        when(messages.sendStaffInvite(anyString(), anyString(), anyString(), anyLong(), anyString(), anyLong()))
                .thenReturn(true);
        return s;
    }

    @Test
    void normalizeIsCaseInsensitiveAndLenient() {
        assertThat(StaffInviteService.normalizePlatform(" ios ")).isEqualTo("IOS");
        assertThat(StaffInviteService.normalizePlatform("Android")).isEqualTo("ANDROID");
        assertThat(StaffInviteService.normalizePlatform("windows")).isNull();
        assertThat(StaffInviteService.normalizePlatform(null)).isNull();
    }

    @Test
    void iosIsNotQueuedForAndroidTesters() {
        Map<String, Object> r = service(null).invite(5L, "ios");
        verify(testers, never()).queueQuietly(anyString(), anyString(), anyString(), anyString());
        assertThat(r.get("platform")).isEqualTo("IOS");
    }

    @Test
    void androidIsQueued() {
        service(null).invite(5L, "ANDROID");
        verify(testers).queueQuietly(eq("n@example.test"), eq("Nigar"), eq("BUSINESS"), eq("STAFF_INVITE"));
    }

    @Test
    void absentPlatformKeepsLegacyQueueing() {
        Map<String, Object> r = service(null).invite(5L, null);
        verify(testers).queueQuietly(eq("n@example.test"), eq("Nigar"), eq("BUSINESS"), eq("STAFF_INVITE"));
        assertThat(r.get("platform")).isNull();
    }

    @Test
    void reInviteWithoutPlatformReusesStoredOne() {
        service("IOS").invite(5L, null);
        verify(testers, never()).queueQuietly(anyString(), anyString(), anyString(), anyString());
    }
}

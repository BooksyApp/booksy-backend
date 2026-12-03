package com.booksy.staff.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.auth.api.StaffAccountApi;
import com.booksy.notification.api.PlatformMessageApi;

/** MULTI-ROLE: a customer account may take a team seat with the same sign-in (it used to be a 409). */
class StaffInviteMultiRoleTest {

    private JdbcTemplate jdbc;
    private StaffAccountApi accounts;
    private StaffInviteService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        accounts = mock(StaffAccountApi.class);
        svc = new StaffInviteService(jdbc, mock(PlatformMessageApi.class), accounts);
        when(jdbc.queryForObject(contains("SELECT COUNT(*) FROM staff WHERE business_id"), eq(Integer.class), any(), any(), any()))
                .thenReturn(0);
    }

    private Map<String, Object> invite(String email) {
        Map<String, Object> m = new HashMap<>();
        m.put("business_id", 31L);
        m.put("staff_id", 12L);
        m.put("email", email);
        m.put("expires_at", Timestamp.valueOf(LocalDateTime.now().plusDays(3)));
        m.put("accepted_at", null);
        m.put("revoked_at", null);
        m.put("token_hash", "th");
        m.put("staff_name", "Aysel");
        m.put("is_active", true);
        m.put("salon_name", "Salon");
        return m;
    }

    @Test
    @DisplayName("case 2 (anonymous): a customer account accepts with its own password, no 409")
    void anonymousAcceptByCustomer() {
        when(jdbc.queryForList(contains("WHERE i.token_hash"), any(Object[].class))).thenReturn(List.of(invite("c@x.test")));
        when(accounts.find("c@x.test")).thenReturn(new StaffAccountApi.Account(5L, "c@x.test", "CUSTOMER"));
        when(accounts.passwordMatches("c@x.test", "pw")).thenReturn(true);

        Map<String, Object> out = svc.accept("tok", null, null, "pw");

        assertThat(out.get("email")).isEqualTo("c@x.test");
        verify(jdbc).update(contains("UPDATE staff SET user_id"), eq(5L), eq(12L));
    }

    @Test
    @DisplayName("anonymous accept still needs the account's password, and never links an administrator")
    void anonymousAcceptStillProvesThePassword() {
        when(jdbc.queryForList(contains("WHERE i.token_hash"), any(Object[].class))).thenReturn(List.of(invite("c@x.test")));
        when(accounts.find("c@x.test")).thenReturn(new StaffAccountApi.Account(5L, "c@x.test", "CUSTOMER"));
        when(accounts.passwordMatches("c@x.test", "bad")).thenReturn(false);
        assertThatThrownBy(() -> svc.accept("tok", null, null, "bad")).hasMessageContaining("401");

        when(accounts.find("c@x.test")).thenReturn(new StaffAccountApi.Account(5L, "c@x.test", "ADMIN"));
        assertThatThrownBy(() -> svc.accept("tok", null, null, "pw")).hasMessageContaining("409");
        verify(jdbc, never()).update(contains("UPDATE staff SET user_id"), anyLong(), anyLong());
    }

    @Test
    @DisplayName("case 2 (signed in): the invitation addressed to the account's own email is accepted")
    void signedInAccept() {
        when(jdbc.queryForList(contains("WHERE i.id = ?"), any(Object[].class))).thenReturn(List.of(invite("c@x.test")));
        when(accounts.find("C@x.test")).thenReturn(new StaffAccountApi.Account(5L, "c@x.test", "CUSTOMER"));

        var joined = svc.acceptSignedIn(77L, 5L, "C@x.test");

        assertThat(joined.businessId()).isEqualTo(31L);
        assertThat(joined.salonName()).isEqualTo("Salon");
        verify(jdbc).update(contains("UPDATE staff SET user_id"), eq(5L), eq(12L));
        verify(jdbc).update(contains("UPDATE staff_invites SET accepted_at"), eq("th"));
    }

    @Test
    @DisplayName("signed in: someone else's invitation (forwarded link / guessed id) is a plain 404 and changes nothing")
    void signedInAcceptOfAnotherPersonsInvitation() {
        when(jdbc.queryForList(contains("WHERE i.id = ?"), any(Object[].class))).thenReturn(List.of(invite("other@x.test")));
        when(accounts.find(anyString())).thenReturn(new StaffAccountApi.Account(5L, "c@x.test", "CUSTOMER"));

        assertThatThrownBy(() -> svc.acceptSignedIn(77L, 5L, "c@x.test")).hasMessageContaining("404");
        verify(jdbc, never()).update(contains("UPDATE staff SET user_id"), anyLong(), anyLong());
    }

    @Test
    @DisplayName("signed in: an administrator account cannot join a team; an unknown id is a 404")
    void signedInAcceptRefusals() {
        when(jdbc.queryForList(contains("WHERE i.id = ?"), any(Object[].class))).thenReturn(List.of(invite("a@x.test")));
        when(accounts.find("a@x.test")).thenReturn(new StaffAccountApi.Account(9L, "a@x.test", "ADMIN"));
        assertThatThrownBy(() -> svc.acceptSignedIn(77L, 9L, "a@x.test")).hasMessageContaining("403");

        when(jdbc.queryForList(contains("WHERE i.id = ?"), any(Object[].class))).thenReturn(List.of());
        assertThatThrownBy(() -> svc.acceptSignedIn(1L, 5L, "c@x.test")).hasMessageContaining("404");
    }

    @Test
    @DisplayName("signed in: a used invitation is gone (410)")
    void usedInvitation() {
        Map<String, Object> used = invite("c@x.test");
        used.put("accepted_at", Timestamp.valueOf(LocalDateTime.now().minusDays(1)));
        when(jdbc.queryForList(contains("WHERE i.id = ?"), any(Object[].class))).thenReturn(List.of(used));
        assertThatThrownBy(() -> svc.acceptSignedIn(77L, 5L, "c@x.test")).hasMessageContaining("410");
    }
}

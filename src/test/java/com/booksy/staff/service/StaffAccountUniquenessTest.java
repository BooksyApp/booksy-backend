package com.booksy.staff.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.auth.api.StaffAccountApi;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.web.CodedStatusException;

/** A team member's email may not already belong to a booqi account (one email, one account). */
class StaffAccountUniquenessTest {

    private StaffInviteService invites(StaffAccountApi accounts, Integer ownerCount) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        lenient().when(jdbc.queryForObject(any(String.class), eq(Integer.class), any(), any())).thenReturn(ownerCount);
        return new StaffInviteService(jdbc, mock(PlatformMessageApi.class), accounts);
    }

    @Test
    void staffEmailOfAnExistingAccountIs409EmailTakenEvenWithDifferentCase() {
        StaffAccountApi accounts = mock(StaffAccountApi.class);
        when(accounts.find("maria@example.com")).thenReturn(new StaffAccountApi.Account(9L, "maria@example.com", "CUSTOMER"));
        assertThatThrownBy(() -> invites(accounts, 0).requireNoExistingAccount(1L, "Maria@Example.com"))
                .isInstanceOfSatisfying(CodedStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getCode()).isEqualTo("EMAIL_TAKEN");
                    assertThat(e.getReason()).contains("artıq booqi hesabı var");
                });
    }

    @Test
    void staffWithNoAccountOrTheSalonOwnersOwnEmailPasses() {
        StaffAccountApi none = mock(StaffAccountApi.class);
        invites(none, 0).requireNoExistingAccount(1L, "fresh@example.com");

        StaffAccountApi owner = mock(StaffAccountApi.class);
        when(owner.find(any())).thenReturn(new StaffAccountApi.Account(3L, "owner@example.com", "BUSINESS_OWNER"));
        invites(owner, 1).requireNoExistingAccount(1L, "owner@example.com");
    }
}

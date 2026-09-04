package com.booksy.invitation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #81: invitation acceptance is authorized by invitee identity, not business ownership.
 * #72: logic now lives in InvitationService; the controller just delegates, so these
 * exercise the controller → service path against a mocked JdbcTemplate.
 */
class InvitationControllerTest {

    private JdbcTemplate jdbc;
    private InvitationController controller;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        InvitationService service = new InvitationService(
                jdbc, mock(com.booksy.platform.web.IdempotencyGuard.class));
        controller = new InvitationController(service);
    }

    private void invitationExists(String clientEmail) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", 5L);
        row.put("client_email", clientEmail);
        row.put("status", "PENDING");
        when(jdbc.queryForList(contains("FROM invitations WHERE id = ?"), eq(5L)))
                .thenReturn(List.of(row));
    }

    private static Authentication caller(String email) {
        Authentication a = mock(Authentication.class);
        when(a.getName()).thenReturn(email);
        return a;
    }

    @Test
    void invitedPersonCanAccept() {
        invitationExists("invitee@x.test");

        controller.accept(5L, caller("Invitee@X.test"), null);   // case-insensitive match

        verify(jdbc).update(contains("SET status = 'ACCEPTED'"), eq(5L));
    }

    @Test
    void anotherUserCannotAccept() {
        invitationExists("invitee@x.test");

        assertThatThrownBy(() -> controller.accept(5L, caller("someone-else@x.test"), null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
        verify(jdbc, never()).update(any(String.class), any(Object.class));
    }

    @Test
    void adminCanAcceptOnBehalf() {
        invitationExists("invitee@x.test");

        controller.accept(5L, caller("ops@booksy.com"), "ADMIN");

        verify(jdbc).update(contains("SET status = 'ACCEPTED'"), eq(5L));
    }

    @Test
    void missingInvitationIs404() {
        when(jdbc.queryForList(contains("FROM invitations WHERE id = ?"), eq(9L))).thenReturn(List.of());

        assertThatThrownBy(() -> controller.accept(9L, caller("x@x.test"), null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void deleteMissingInvitationIs404() {
        when(jdbc.update(contains("DELETE FROM invitations"), eq(9L))).thenReturn(0);

        assertThatThrownBy(() -> controller.delete(9L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void deleteExistingInvitationSucceeds() {
        when(jdbc.update(contains("DELETE FROM invitations"), eq(5L))).thenReturn(1);

        controller.delete(5L);   // no throw
    }

    @Test
    void createDerivesInvitedByFromHeaderNotBody() {
        InvitationCreateRequest body = new InvitationCreateRequest(
                1L, "new@x.test", null, null, null, null, 999L /* spoof attempt */);
        when(jdbc.queryForObject(contains("INSERT INTO invitations"), eq(Long.class),
                any(), any(), any(), any(), any(), any(), any())).thenReturn(5L);
        when(jdbc.queryForList(contains("FROM invitations WHERE id = ?"), eq(5L)))
                .thenReturn(List.of(Map.of("id", 5L)));

        controller.create(body, "42", null);

        // invited_by is the 5th value param (after business_id, client_email, client_name, referral_code)
        verify(jdbc).queryForObject(contains("INSERT INTO invitations"), eq(Long.class),
                any(), any(), any(), any(), eq(42L), any(), any());
    }

    // ── #72: getByCode ownership enforcement (was authorizeBusinessAccess) ──────

    private void invitationByCode(long businessId) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", 7L);
        row.put("business_id", businessId);
        row.put("client_email", "c@x.test");
        when(jdbc.queryForList(contains("WHERE referral_code = ?"), eq("ABC123")))
                .thenReturn(List.of(row));
    }

    @Test
    void getByCodeForbiddenForNonOwner() {
        invitationByCode(42L);
        when(jdbc.query(contains("owner_id FROM businesses"), any(ResultSetExtractor.class), eq(42L)))
                .thenReturn(100L);   // owned by user 100

        assertThatThrownBy(() -> controller.getByCode("ABC123", "200", null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
    }

    @Test
    void getByCodeAllowedForOwnerAndAdminAndInternal() {
        invitationByCode(42L);
        when(jdbc.query(contains("owner_id FROM businesses"), any(ResultSetExtractor.class), eq(42L)))
                .thenReturn(100L);

        assertThat(controller.getByCode("ABC123", "100", null)).containsEntry("id", 7L);   // owner
        assertThat(controller.getByCode("ABC123", "999", "ADMIN")).containsEntry("id", 7L); // admin bypass
        assertThat(controller.getByCode("ABC123", null, null)).containsEntry("id", 7L);     // internal (no identity)
    }
}

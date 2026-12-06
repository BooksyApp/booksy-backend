package com.booksy.growth.assisted;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.audit.AuditLogService;

/** No database: the refusal rule (owner already accepted) and the mail-once rule of "Dəvəti ləğv et". */
class AssistedCancelTest {

    private JdbcTemplate jdbc;
    private PlatformMessageApi messages;
    private AssistedSalonService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        messages = mock(PlatformMessageApi.class);
        svc = new AssistedSalonService(jdbc, mock(PasswordEncoder.class), messages, mock(AuditLogService.class), null);
        ReflectionTestUtils.setField(svc, "hubUrl", "https://business.example.test/");
        when(jdbc.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);
    }

    private void row(Object claimedAt, Object revokedAt, Object cancelMailAt) {
        Map<String, Object> r = new HashMap<>();
        r.put("business_id", 7L);
        r.put("owner_user_id", 3L);
        r.put("owner_email", "owner@example.test");
        r.put("existing_account", false);
        r.put("token_hash", "h");
        r.put("claimed_at", claimedAt);
        r.put("revoked_at", revokedAt);
        r.put("cancel_email_sent_at", cancelMailAt);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(r));
    }

    @Test
    void acceptedOwnerIsRefusedWith409AndNothingIsChangedOrMailed() {
        row(new Timestamp(1), null, null);
        assertThatThrownBy(() -> svc.cancel(7, true, null, "admin@x", 1L)).isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode().value()).isEqualTo(409);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(messages, never()).sendAssistedSalonInviteCancelled(any(), any(), any(), any());
        assertThatThrownBy(() -> svc.cancelPreview(7)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void emailGoesOutOnceWithTheDefaultTextToTheInviteAddressOnly() {
        row(null, null, null);
        when(messages.sendAssistedSalonInviteCancelled(any(), any(), any(), any())).thenReturn(true);
        Map<String, Object> out = svc.cancel(7, true, "  ", "admin@x", 1L);
        assertThat(out.get("emailSent")).isEqualTo(true);
        verify(messages, times(1)).sendAssistedSalonInviteCancelled(eq("owner@example.test"), eq(7L), eq(AssistedSalonService.CANCEL_SUBJECT),
                eq(AssistedSalonService.defaultCancelText("https://business.example.test/register")));
    }

    @Test
    void secondCancelNeverMailsAgain() {
        row(null, new Timestamp(1), new Timestamp(2));   // already revoked and already mailed
        Map<String, Object> out = svc.cancel(7, true, "yeni mətn", "admin@x", 1L);
        assertThat(out.get("emailSent")).isEqualTo(false);
        assertThat(out.get("alreadyEmailed")).isEqualTo(true);
        verify(messages, never()).sendAssistedSalonInviteCancelled(any(), anyLong(), any(), any());
    }

    @Test
    void noEmailRequestedMeansNoEmail() {
        row(null, null, null);
        assertThat(svc.cancel(7, false, "x", "admin@x", 1L).get("emailSent")).isEqualTo(false);
        verify(messages, never()).sendAssistedSalonInviteCancelled(any(), any(), any(), any());
    }

    @Test
    void editedTextIsSentAndOverlongTextIsRejected() {
        row(null, null, null);
        when(messages.sendAssistedSalonInviteCancelled(any(), any(), any(), any())).thenReturn(true);
        svc.cancel(7, true, "Salam, dəvəti bağladıq.\r\nSağ olun", "admin@x", 1L);
        verify(messages).sendAssistedSalonInviteCancelled(any(), any(), any(), eq("Salam, dəvəti bağladıq.\nSağ olun"));
        assertThatThrownBy(() -> svc.cancel(7, true, "a".repeat(2000), "admin@x", 1L)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void failedQueueClearsTheStampSoTheAdminCanRetry() {
        row(null, null, null);
        when(messages.sendAssistedSalonInviteCancelled(any(), any(), any(), any())).thenReturn(false);
        assertThat(svc.cancel(7, true, null, "admin@x", 1L).get("emailSent")).isEqualTo(false);
        verify(jdbc).update(eq("UPDATE assisted_salons SET cancel_email_sent_at = NULL WHERE business_id = ?"), eq(7L));
    }
}

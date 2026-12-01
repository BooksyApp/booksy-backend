package com.booksy.approvalflow;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.business.service.BusinessApprovalService;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.notification.api.SalonPushApi;
import com.booksy.platform.approval.SalonApprovalState;
import com.booksy.platform.audit.AuditLogService;

/** The owner hears about the decision by email + push + inbox, and a failing email never blocks the rest. */
class BusinessApprovalNotifyTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PlatformMessageApi messages = mock(PlatformMessageApi.class);
    private final SalonPushApi push = mock(SalonPushApi.class);
    private final BusinessApprovalService svc = new BusinessApprovalService(jdbc, mock(SalonApprovalState.class), messages,
            push, mock(AuditLogService.class), "");

    private void decided(String status, String reason) {
        Map<String, Object> row = new HashMap<>();
        row.put("name", "Leyla Beauty");
        row.put("approval_status", status);
        row.put("rejected_reason", reason);
        row.put("approval_mail_queued_at", null);
        row.put("email", "leyla@example.az");
        when(jdbc.queryForList(contains("approval_mail_queued_at, u.email"), eq(9L))).thenReturn(List.of(row));
    }

    @Test
    void approvalSendsEmailPushAndInbox() {
        decided("APPROVED", null);
        when(messages.sendBusinessApprovalDecision(anyString(), anyLong(), anyString(), eq(true), isNull())).thenReturn(true);

        svc.retryDecisionMails();   // nothing pending in the mock: no-op
        invokeNotify(true, null);

        verify(messages).sendBusinessApprovalDecision("leyla@example.az", 9L, "Leyla Beauty", true, null);
        verify(push).notifyTeam(eq(9L), isNull(), eq(BusinessApprovalService.PUSH_APPROVED), contains("təsdiqləndi"), anyString(), any());
        verify(jdbc).update(contains("SET approval_mail_queued_at = now()"), eq(9L), eq("APPROVED"));
    }

    @Test
    void rejectionCarriesTheReason() {
        decided("REJECTED", "Ünvan yoxlanmadı");
        when(messages.sendBusinessApprovalDecision(anyString(), anyLong(), anyString(), eq(false), anyString())).thenReturn(true);
        invokeNotify(false, "Ünvan yoxlanmadı");
        verify(messages).sendBusinessApprovalDecision("leyla@example.az", 9L, "Leyla Beauty", false, "Ünvan yoxlanmadı");
        verify(push).notifyTeam(eq(9L), isNull(), eq(BusinessApprovalService.PUSH_REJECTED), anyString(), contains("Ünvan yoxlanmadı"), any());
    }

    @Test
    void aFailingEmailDoesNotStopThePushAndIsLeftForTheRetry() {
        decided("APPROVED", null);
        when(messages.sendBusinessApprovalDecision(anyString(), anyLong(), anyString(), eq(true), isNull()))
                .thenThrow(new RuntimeException("SMTP down"));
        invokeNotify(true, null);
        verify(push).notifyTeam(eq(9L), isNull(), eq(BusinessApprovalService.PUSH_APPROVED), anyString(), anyString(), any());
        verify(jdbc, never()).update(contains("SET approval_mail_queued_at = now()"), any(), any());
    }

    private void invokeNotify(boolean approved, String reason) {
        try {
            var m = BusinessApprovalService.class.getDeclaredMethod("notifyOwner", long.class, boolean.class, String.class);
            m.setAccessible(true);
            m.invoke(svc, 9L, approved, reason);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }
}

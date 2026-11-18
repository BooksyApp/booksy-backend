package com.booksy.platform.audit;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** #297: what gets audited and what doesn't. */
class AuditLogInterceptorTest {

    private final AuditLogService audit = mock(AuditLogService.class);
    private final AuditLogInterceptor interceptor = new AuditLogInterceptor(audit, mock(com.booksy.platform.ids.api.PublicIds.class), mock(org.springframework.jdbc.core.JdbcTemplate.class));

    private void call(String method, String uri, int status, String userId) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.setRequestURI(uri);
        if (userId != null) req.addHeader("X-User-Id", userId);
        MockHttpServletResponse res = new MockHttpServletResponse();
        res.setStatus(status);
        interceptor.afterCompletion(req, res, new Object(), null);
    }

    @Test
    void recordsASuccessfulMutation() {
        call("PUT", "/api/staff/42", 200, "7");
        verify(audit).record(isNull(), eq(7L), eq("PUT"), eq("staff"), eq("42"),
                eq("/api/staff/42"), eq(200), any());
    }

    @Test
    void pullsBusinessIdFromTheBusinessesPath() {
        call("PUT", "/api/businesses/9/settings", 200, "7");
        verify(audit).record(eq(9L), eq(7L), eq("PUT"), eq("businesses"), eq("9"), any(), eq(200), any());
    }

    @Test
    void ignoresReadsFailuresAndUnauditedPaths() {
        call("GET", "/api/staff/42", 200, "7");        // read
        call("PUT", "/api/staff/42", 422, "7");        // failed
        call("POST", "/api/auth/login", 200, null);    // not an audited entity
        verify(audit, never()).record(any(), any(), any(), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt(), any());
    }
}

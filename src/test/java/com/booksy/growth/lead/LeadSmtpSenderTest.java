package com.booksy.growth.lead;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.booksy.platform.security.AdminAccess;

class LeadSmtpSenderTest {

    private static LeadSmtpSender sender(boolean enabled, String user, String pass) {
        return new LeadSmtpSender(enabled, "smtp.invalid", 465, user, pass, true, "support@x.invalid", "booqi");
    }

    @Test
    void notReadyWhenDisabledOrCredentialsBlank() {
        assertFalse(sender(false, "u@x.invalid", "p").ready());
        assertFalse(sender(true, "", "p").ready());
        assertFalse(sender(true, "u@x.invalid", "").ready());
        assertTrue(sender(true, "u@x.invalid", "p").ready());
    }

    @Test
    void htmlEscapesBody() {
        assertTrue(LeadSmtpSender.html("<b>x</b>\nline").contains("&lt;b&gt;x&lt;/b&gt;<br>line"));
    }

    @Test
    void adminLevelsForLeads() {
        assertTrue(AdminAccess.allowed("OPERATOR", "PATCH", "/api/admin/salon-leads/abc"));
        assertTrue(AdminAccess.allowed("OPERATOR", "POST", "/api/admin/salon-leads/abc/send-invite-reply"));
        assertFalse(AdminAccess.allowed("OPERATOR", "POST", "/api/admin/salon-leads/test-email"));
        assertTrue(AdminAccess.allowed("FULL", "POST", "/api/admin/salon-leads/test-email"));
        assertTrue(AdminAccess.allowed("SUPPORT", "GET", "/api/admin/salon-leads"));
        assertFalse(AdminAccess.allowed("SUPPORT", "PATCH", "/api/admin/salon-leads/abc"));
        assertEquals(true, AdminAccess.allowed("OPERATOR", "GET", "/api/admin/salon-leads/test-email"));
    }
}

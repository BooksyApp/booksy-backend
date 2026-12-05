package com.booksy.platform.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AdminWowTextTest {

    @Test
    void auditTextMapsKnownActionsAndKeepsUnknown() {
        assertTrue(AdminWowService.auditText("business.suspend", "spam", "a@b.az").startsWith("Salon dayandırıldı: spam"));
        assertEquals("custom.thing", AdminWowService.auditText("custom.thing", null, null));
    }

    @Test
    void toneAndReason() {
        assertEquals("warn", AdminWowService.bookingTone("NO_SHOW"));
        assertEquals("ok", AdminWowService.bookingTone("COMPLETED"));
        assertEquals("şifrə səhvdir", AdminWowService.loginReason("WRONG_PASSWORD"));
    }
}

package com.booksy.platform.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class AdminListsServiceTest {

    @Test
    void noteIsCleanedAndClipped() {
        assertNull(AdminListsService.sanitizeNote("  \n "));
        assertNull(AdminListsService.sanitizeNote(null));
        assertEquals("a b script", AdminListsService.sanitizeNote("a\tb <script>"));
        assertEquals(300, AdminListsService.sanitizeNote("x".repeat(500)).length());
    }

    @Test
    void reminderTextUsesFixedTemplateAndSignature() {
        String t = AdminListsService.remindText("SERVICES", "Lale Studio", "Zəng edin <b>");
        assertTrue(t.contains("Lale Studio"));
        assertTrue(t.contains("«Xidmətlər»"));
        assertTrue(t.contains("Qeyd: Zəng edin b"));
        assertFalse(t.contains("<"));
        assertTrue(t.endsWith("booqi komandası"));
        assertFalse(AdminListsService.remindText("HOURS", "X", null).contains("Qeyd:"));
        assertNull(AdminListsService.remindText("NOPE", "X", null));
    }
}

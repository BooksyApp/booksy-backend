package com.booksy.platform.ops;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SearchLogNormalizeTest {

    @Test
    void lowercasesTrimsCollapsesAndClips() {
        assertEquals("manikür baki", SearchLogService.normalize("  Manikür   BAKI "));
        assertEquals(80, SearchLogService.normalize("a".repeat(200)).length());
    }

    @Test
    void dropsEmailsPhonesAndTooShort() {
        assertNull(SearchLogService.normalize("ali@example.com"));
        assertNull(SearchLogService.normalize("+994 50 123 45 67 manikur".replace(" ", "")));
        assertNull(SearchLogService.normalize("x"));
        assertNull(SearchLogService.normalize(null));
        assertEquals("saç 2 nəfər", SearchLogService.normalize("Saç 2 nəfər"));
    }
}

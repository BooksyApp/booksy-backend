package com.booksy.looks.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class LooksServiceTest {

    @Test
    void distanceBakuToGanjaIsAboutThreeHundredKm() {
        double km = LooksService.km(40.4093, 49.8671, 40.6828, 46.3606);
        assertTrue(km > 250 && km < 330, "was " + km);
    }

    @Test
    void tagsAreCleanedCappedAndJoined() {
        assertNull(LooksService.tagsOf(null));
        assertNull(LooksService.tagsOf(List.of(" ", "")));
        assertEquals("balayage,blond", LooksService.tagsOf(List.of(" balayage ", "blond", "")));
        assertEquals("a b", LooksService.tagsOf(List.of("a,b")));
    }

    @Test
    void textTrimsAndTruncates() {
        assertNull(LooksService.text("   ", 10));
        assertEquals("abc", LooksService.text("  abc ", 10));
        assertEquals("abcde", LooksService.text("abcdefgh", 5));
    }
}

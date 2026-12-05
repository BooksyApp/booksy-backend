package com.booksy.platform.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;

import org.junit.jupiter.api.Test;

import com.booksy.platform.admin.SettingsChangeRules.Verdict;

class SettingsChangeRulesTest {

    @Test
    void secretNames() {
        Set<String> w = Set.of("custom.thing");
        assertTrue(SettingsChangeRules.isSecret("stripe.secret_key", w));
        assertTrue(SettingsChangeRules.isSecret("app.alert_telegram_token", w));
        assertTrue(SettingsChangeRules.isSecret("x.PASSWORD", w));
        assertTrue(SettingsChangeRules.isSecret("custom.thing", w));
        assertFalse(SettingsChangeRules.isSecret("web.maintenance", w));
        assertFalse(SettingsChangeRules.isSecret("support.email", w));
    }

    @Test
    void maskKeepsOnlyLastFour() {
        assertEquals("···· 7890", SettingsChangeRules.mask("sk_live_1234567890"));
        assertEquals("", SettingsChangeRules.mask(null));
    }

    @Test
    void revertGuard() {
        assertEquals(Verdict.MASKED, SettingsChangeRules.revertVerdict(true, "a", "a", true));
        assertEquals(Verdict.OK, SettingsChangeRules.revertVerdict(false, "a", "a", false));
        assertEquals(Verdict.CURRENT_DIFFERS, SettingsChangeRules.revertVerdict(false, "b", "a", false));
        assertEquals(Verdict.OK, SettingsChangeRules.revertVerdict(false, "b", "a", true));
        assertEquals(Verdict.OK, SettingsChangeRules.revertVerdict(false, null, "", false));
    }
}

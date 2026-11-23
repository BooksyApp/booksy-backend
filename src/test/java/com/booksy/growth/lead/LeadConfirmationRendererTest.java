package com.booksy.growth.lead;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class LeadConfirmationRendererTest {

    LeadConfirmationRenderer r = new LeadConfirmationRenderer();

    static SalonLead lead(String locale, String salon, String contact) {
        return new SalonLead(1, UUID.randomUUID(), salon, contact, "+994501234567", "a@b.az", "Nizami 12", null, null,
                null, null, locale, "NEW", null, null, null, Instant.parse("2026-11-23T10:00:00Z"), Instant.now(), Instant.now());
    }

    @Test
    void escapesHtmlInTokenValues() {
        var out = r.render(lead("az", "<script>alert(1)</script> & \"Co\"", "A'li <b>"));
        assertFalse(out.html().contains("<script>"));
        assertTrue(out.html().contains("&lt;script&gt;alert(1)&lt;/script&gt; &amp; &quot;Co&quot;"));
        assertTrue(out.html().contains("A&#39;li &lt;b&gt;"));
        assertFalse(out.html().contains("{{"));
        assertFalse(out.text().contains("{{"));
    }

    @Test
    void stripsLineBreaksAndPicksLocale() {
        var out = r.render(lead("en", "Salon\r\nBcc: evil@x.com", "Ann"));
        assertFalse(out.text().contains("\r"));
        assertTrue(out.text().contains("Salon  Bcc: evil@x.com") || out.text().contains("Salon Bcc: evil@x.com"));
        assertEquals("Your application is received ✓ booqi", out.subject());
        assertTrue(r.render(lead("ru", "S", "N")).subject().startsWith("Ваша заявка"));
        assertEquals("Müraciətiniz qəbul olundu ✓ booqi", r.render(lead("xx", "S", "N")).subject());
    }

    @Test
    void replacesTokensAndFormatsDate() {
        var out = r.render(lead("az", "Salon X", "Aysel"));
        assertTrue(out.html().contains("Salon X") && out.html().contains("Aysel"));
        assertTrue(out.text().contains("23.11.2026 14:00"));
        assertTrue(out.text().contains("2026"));
        assertEquals("a b", LeadConfirmationRenderer.clean("a\r\nb").replace("  ", " "));
        assertEquals("v", LeadConfirmationRenderer.fill("{{x}}", Map.of("x", "v"), true));
    }
}

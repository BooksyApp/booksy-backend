package com.booksy.platform.settings;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * FG-W1-03: how a salon reaches booqi support — the WhatsApp number and e-mail ops set in the
 * admin (platform_settings, changeable without a deploy) and whether this salon gets priority
 * support (a live İlk 100 member). An empty number means "no WhatsApp button" — the hub hides it.
 * Hub-only (salon panel route); tenant-checked by /api/businesses/{businessId}.
 */
@RestController
public class SalonSupportController {

    private final JdbcTemplate jdbc;

    public SalonSupportController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/businesses/{businessId}/support")
    public Map<String, Object> support(@PathVariable long businessId) {
        Map<String, String> settings = new LinkedHashMap<>();
        try {
            for (Map<String, Object> r : jdbc.queryForList(
                    "SELECT key, value FROM platform_settings WHERE key IN ('support.whatsapp', 'support.email')")) {
                settings.put(String.valueOf(r.get("key")), r.get("value") == null ? "" : String.valueOf(r.get("value")));
            }
        } catch (Exception e) {
            // No settings table yet: no number, no address — the buttons simply stay hidden.
        }
        List<String> tier = jdbc.queryForList(
                "SELECT ilk100_status FROM businesses WHERE id = ?", String.class, businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("whatsapp", settings.getOrDefault("support.whatsapp", "").replaceAll("[^0-9]", ""));
        out.put("email", settings.getOrDefault("support.email", "").trim());
        out.put("priority", !tier.isEmpty() && "live".equals(tier.get(0)));
        return out;
    }
}

package com.booksy.platform.settings;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Whether new accounts may be opened, from the admin's settings (signups.customers_open /
 * signups.businesses_open). The switches used to be read only by /api/public/platform, so
 * closing sign-ups hid nothing on the server: registration went on working.
 */
@Component
public class SignupGate {

    private final JdbcTemplate jdbc;

    public SignupGate(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** role is CUSTOMER or BUSINESS_OWNER. Open unless the admin set the switch to "false". */
    public boolean isOpen(String role) {
        String key = "BUSINESS_OWNER".equals(role) ? "signups.businesses_open" : "signups.customers_open";
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
            return v.isEmpty() || !"false".equalsIgnoreCase(String.valueOf(v.get(0)).trim());
        } catch (Exception e) {
            return true;   // a missing table must not stop sign-ups
        }
    }

    /** Throws {@link SignupsClosedException} (403, code SIGNUPS_CLOSED) when the switch is off. */
    public void requireOpen(String role) {
        if (!isOpen(role)) {
            throw new SignupsClosedException("BUSINESS_OWNER".equals(role));
        }
    }
}

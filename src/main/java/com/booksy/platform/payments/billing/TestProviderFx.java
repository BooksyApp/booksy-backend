package com.booksy.platform.payments.billing;

import java.math.BigDecimal;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The AZN to EUR rate the Stripe (test) provider converts with, set by the admin in Settings
 * ({@code platform_settings.billing.azn_eur_rate}). Test-provider only: when a provider that bills
 * AZN natively (Epoint) replaces Stripe, nothing converts and this is unused.
 */
@Component
@RequiredArgsConstructor
public class TestProviderFx {

    public static final String KEY = "billing.azn_eur_rate";

    private final JdbcTemplate jdbc;

    /** The configured rate, or null when it is missing or not a positive number. */
    public BigDecimal aznToEur() {
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, KEY);
            if (v.isEmpty()) return null;
            BigDecimal r = new BigDecimal(v.get(0).trim());
            return r.signum() > 0 ? r : null;
        } catch (RuntimeException e) {
            return null;
        }
    }
}

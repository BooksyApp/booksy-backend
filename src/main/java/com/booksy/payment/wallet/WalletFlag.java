package com.booksy.payment.wallet;

import java.math.BigDecimal;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/** The platform switch behind the whole wallet. Off unless an admin turned it on. */
@Component
public class WalletFlag {

    private final JdbcTemplate jdbc;

    public WalletFlag(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private String setting(String key) {
        List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
        return v.isEmpty() || v.get(0) == null ? null : v.get(0).trim();
    }

    public boolean enabled() {
        return "true".equalsIgnoreCase(setting("wallet.enabled"));
    }

    /** Every non-admin wallet endpoint starts here: a switched-off wallet does not exist. */
    public void require() {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
    }

    /**
     * The platform-wide commission on everything booqi pays out to salons: {@code
     * platform.commission_percent}, falling back to the older {@code wallet.commission_percent},
     * then 0. Out-of-range or unparsable values count as unset.
     */
    public BigDecimal commissionPercent() {
        BigDecimal p = percent("platform.commission_percent");
        if (p == null) p = percent("wallet.commission_percent");
        return p == null ? BigDecimal.ZERO.setScale(2) : p;
    }

    private BigDecimal percent(String key) {
        try {
            BigDecimal p = new BigDecimal(setting(key));
            if (p.signum() < 0 || p.compareTo(new BigDecimal("100")) > 0) return null;
            return p.setScale(2, java.math.RoundingMode.HALF_UP);
        } catch (Exception e) {
            return null;
        }
    }

    public BigDecimal topupMin() {
        return decimal("wallet.topup_min", "5");
    }

    public BigDecimal topupMax() {
        return decimal("wallet.topup_max", "500");
    }

    private BigDecimal decimal(String key, String dflt) {
        try {
            return new BigDecimal(setting(key)).setScale(2, java.math.RoundingMode.HALF_UP);
        } catch (Exception e) {
            return new BigDecimal(dflt).setScale(2);
        }
    }
}

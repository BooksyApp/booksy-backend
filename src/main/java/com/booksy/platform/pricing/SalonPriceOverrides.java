package com.booksy.platform.pricing;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Per-salon price overrides (shared kernel: billing, promotion and packs all read them). The
 * per-country default always exists; an override, when present, wins. The ops admin is the only
 * writer, so prices are maintained in exactly one place and the payment provider holds none.
 */
@Service
@RequiredArgsConstructor
public class SalonPriceOverrides {

    public enum Kind { PLAN, PROMO_PACKAGE, MESSAGE_PACK }

    /** What a salon pays: {@code overridden} tells which of the two it is. */
    public record Price(BigDecimal amount, String currency, boolean overridden,
                        BigDecimal defaultAmount, String defaultCurrency) {}

    private final JdbcTemplate jdbc;

    /** The override-or-default price for one catalogue row (ref = internal id of the plan/package/pack). */
    public Price effective(long businessId, Kind kind, long refId, BigDecimal defaultAmount, String defaultCurrency) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT amount, currency FROM salon_price_overrides WHERE business_id = ? AND kind = ? AND ref_id = ?",
                businessId, kind.name(), refId);
        if (rows.isEmpty()) return new Price(defaultAmount, defaultCurrency, false, defaultAmount, defaultCurrency);
        return new Price((BigDecimal) rows.get(0).get("amount"), (String) rows.get(0).get("currency"), true,
                defaultAmount, defaultCurrency);
    }

    /** The override alone, or null. */
    public Price override(long businessId, Kind kind, long refId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT amount, currency FROM salon_price_overrides WHERE business_id = ? AND kind = ? AND ref_id = ?",
                businessId, kind.name(), refId);
        if (rows.isEmpty()) return null;
        return new Price((BigDecimal) rows.get(0).get("amount"), (String) rows.get(0).get("currency"), true, null, null);
    }

    public void set(long businessId, Kind kind, long refId, BigDecimal amount, String currency, String actor) {
        jdbc.update("INSERT INTO salon_price_overrides (business_id, kind, ref_id, amount, currency, set_by) "
                + "VALUES (?,?,?,?,?,?) ON CONFLICT (business_id, kind, ref_id) DO UPDATE SET "
                + "amount = EXCLUDED.amount, currency = EXCLUDED.currency, set_by = EXCLUDED.set_by, updated_at = NOW()",
                businessId, kind.name(), refId, amount, currency.toUpperCase(), actor);
    }

    /** @return true when there was an override to remove */
    public boolean clear(long businessId, Kind kind, long refId) {
        return jdbc.update("DELETE FROM salon_price_overrides WHERE business_id = ? AND kind = ? AND ref_id = ?",
                businessId, kind.name(), refId) > 0;
    }

    /** All overrides of one salon, for the admin Billing tab. */
    public List<Map<String, Object>> list(long businessId) {
        return jdbc.queryForList("SELECT kind, ref_id, amount, currency, set_by, updated_at "
                + "FROM salon_price_overrides WHERE business_id = ?", businessId);
    }
}

package com.booksy.payment.money;

import java.math.BigDecimal;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The settings behind everything else here: the tax rate, the tip presets, the bank
 * account a payout goes to, and the legal identity that appears on an invoice.
 *
 * <p>Kept apart from the branding and booking-rule settings because these are the ones a
 * salon's accountant fills in, not its manager, and because getting one of them wrong is
 * a tax problem rather than a cosmetic one.
 */
@Service
public class MoneySettingsService {

    private static final String COLS =
            "tax_rate, prices_include_tax, tax_number, legal_name, legal_address, "
            + "currency, tips_enabled, tip_presets, payout_iban, payout_account_name, payout_day_of_week, "
            + "platform_fee_percent";

    private final JdbcTemplate jdbc;

    public MoneySettingsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> get(long businessId) {
        try {
            return jdbc.queryForMap("SELECT " + COLS + " FROM businesses WHERE id = ?", businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }
    }

    /**
     * Every field optional; null leaves it alone. {@code platform_fee_percent} is
     * deliberately not settable here — a salon must not be able to change what the
     * platform charges it.
     */
    @Transactional
    public Map<String, Object> update(long businessId, MoneySettings req) {
        get(businessId);
        if (req.taxRatePercent() != null
                && (req.taxRatePercent().signum() < 0 || req.taxRatePercent().compareTo(new BigDecimal("100")) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A tax rate has to be between 0 and 100");
        }
        jdbc.update(
                "UPDATE businesses SET "
                + "tax_rate = COALESCE(?, tax_rate), "
                + "prices_include_tax = COALESCE(?, prices_include_tax), "
                + "tax_number = COALESCE(?, tax_number), "
                + "legal_name = COALESCE(?, legal_name), "
                + "legal_address = COALESCE(?, legal_address), "
                + "currency = COALESCE(?, currency), "
                + "tips_enabled = COALESCE(?, tips_enabled), "
                + "tip_presets = COALESCE(?, tip_presets), "
                + "payout_iban = COALESCE(?, payout_iban), "
                + "payout_account_name = COALESCE(?, payout_account_name), "
                + "payout_day_of_week = COALESCE(?, payout_day_of_week) "
                + "WHERE id = ?",
                req.taxRatePercent(), req.pricesIncludeTax(), req.taxNumber(), req.legalName(), req.legalAddress(),
                req.currency(), req.tipsEnabled(), req.tipPresets(), req.payoutIban(), req.payoutAccountName(),
                req.payoutDayOfWeek(), businessId);
        return get(businessId);
    }

    public record MoneySettings(
            BigDecimal taxRatePercent,
            Boolean pricesIncludeTax,
            String taxNumber,
            String legalName,
            String legalAddress,
            String currency,
            Boolean tipsEnabled,
            String tipPresets,
            String payoutIban,
            String payoutAccountName,
            Integer payoutDayOfWeek) {}
}

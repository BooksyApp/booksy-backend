package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Who a booking's money belongs to, and how much of it booqi keeps.
 *
 * <p>Answers three questions that every charge needs and that no charge in this codebase
 * used to ask: what currency is this salon's, where does the money go, and what is the
 * platform's cut. Before V106 the first was hardcoded ({@code "pln"} in
 * {@link SavedCardService}, {@code "usd"} in {@link PaymentService}) and the other two
 * did not exist.
 *
 * <h2>One rate, quoted once</h2>
 * The percentage stored per country is <em>all-in</em>: booqi's margin and Stripe's
 * processing cost added together and shown to the salon as a single number. The salon is
 * told 12% and receives exactly 88% of every booking. Stripe's own fee is charged to the
 * platform account and never reaches the salon's statement — so booqi absorbs the
 * variance between an EU card and a non-EU one, which is the price of being able to quote
 * a number a salon can predict.
 *
 * <h2>Whose rate</h2>
 * The salon's own {@code platform_fee_percent} when it has one, the country's otherwise —
 * the same precedence {@code PayoutService} applies, so a negotiated rate cannot mean one
 * thing on a card payment and another on a payout.
 *
 * <p>Reads {@code businesses} and {@code supported_countries} through SQL rather than
 * calling the modules that own them: it needs four columns on the booking hot path, and
 * the alternative is a cross-module API round-trip per charge for data that is, in
 * practice, configuration.
 */
@Service
@Slf4j
public class PaymentSplitService {

    /** Falls back to this only when a salon has no country set at all. */
    private static final String FALLBACK_CURRENCY = "PLN";

    private final JdbcTemplate jdbc;

    public PaymentSplitService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * How one charge should be routed.
     *
     * @param currency        ISO 4217, from the salon's country
     * @param destination     the salon's Connect account, or null when it cannot be paid yet
     * @param feeCents        what booqi keeps; 0 when there is no destination to split from
     * @param platformOnly    true when the money will land on the platform account and stop
     *                        there, because the salon has not finished Stripe onboarding
     */
    public record Split(String currency, String destination, long feeCents, boolean platformOnly) {}

    /**
     * Resolve the split for a salon.
     *
     * <p>Never throws. A charge that cannot be split is still a charge that should go
     * through: refusing the customer's money because the salon has not connected Stripe
     * would break every deposit taken today, since no salon is onboarded yet. The money
     * lands on the platform account and {@code platformOnly} says so, which is a
     * reconciliation problem — a recoverable one — rather than a failed booking.
     */
    public Split resolve(Long businessId, BigDecimal amount) {
        if (businessId == null) {
            return new Split(FALLBACK_CURRENCY, null, 0L, true);
        }

        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.stripe_account_id, b.stripe_charges_enabled, b.currency AS business_currency, "
                + "c.currency AS country_currency, "
                // #120: the salon's negotiated rate beats the country's, matching what
                // PayoutService has done since V104 and what that migration's own comment
                // promises. Read as a separate column rather than COALESCEd in SQL so that
                // "no rate agreed" and "agreed zero" stay distinguishable — a salon on 0%
                // is a real arrangement, not a missing one.
                + "b.platform_fee_percent AS salon_fee_percent, "
                + "c.platform_fee_percent AS country_fee_percent, c.platform_fee_fixed "
                + "FROM businesses b LEFT JOIN supported_countries c ON c.code = b.country_code "
                + "WHERE b.id = ?", businessId);
        if (rows.isEmpty()) {
            log.warn("No business {} when resolving a payment split", businessId);
            return new Split(FALLBACK_CURRENCY, null, 0L, true);
        }
        Map<String, Object> row = rows.get(0);

        // The country is the authority (V93 exists precisely because businesses.currency was
        // free text). The salon's own column is the fallback for a salon whose country has
        // not been set yet, and it is kept in step by setBusinessCountry.
        String currency = str(row.get("country_currency"));
        if (currency == null) currency = str(row.get("business_currency"));
        if (currency == null) currency = FALLBACK_CURRENCY;

        String destination = str(row.get("stripe_account_id"));
        boolean canBePaid = destination != null && Boolean.TRUE.equals(row.get("stripe_charges_enabled"));
        if (!canBePaid) {
            if (destination != null) {
                // Started onboarding, never finished. Worth a line in the log: it is the
                // difference between "we owe this salon money" and "this salon is new".
                log.warn("Business {} has a Stripe account but cannot take charges yet; "
                        + "the payment will stay on the platform account", businessId);
            }
            return new Split(currency, null, 0L, true);
        }

        long feeCents = feeCents(amount, row);
        return new Split(currency, destination, feeCents, false);
    }

    /**
     * {@code round(amount × percent / 100) + fixed}, in minor units, clamped to the charge.
     *
     * <p>The clamp is not defensive padding. Stripe rejects an application fee larger than
     * the payment, so a fixed fee of 1.00 on a 0.50 charge — a tiny top-up, a rounding
     * remainder — would fail the whole payment rather than simply leaving nothing to
     * split. Taking the entire small charge is the better failure.
     */
    private long feeCents(BigDecimal amount, Map<String, Object> row) {
        if (amount == null || amount.signum() <= 0) return 0L;
        // A salon rate of zero is an agreement, so only a NULL falls through to the country.
        Object salonRate = row.get("salon_fee_percent");
        BigDecimal percent = salonRate != null ? dec(salonRate) : dec(row.get("country_fee_percent"));
        // The fixed component stays the country's: it exists to absorb the card network's
        // own per-transaction charge, which does not change because a rate was negotiated.
        BigDecimal fixed = dec(row.get("platform_fee_fixed"));
        if (percent.signum() <= 0 && fixed.signum() <= 0) return 0L;

        BigDecimal fee = amount.multiply(percent)
                .divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP)
                .add(fixed);

        long feeCents = fee.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
        long amountCents = amount.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact();
        return Math.max(0L, Math.min(feeCents, amountCents));
    }

    private static BigDecimal dec(Object o) {
        if (o instanceof BigDecimal d) return d;
        if (o instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        return BigDecimal.ZERO;
    }

    private static String str(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o).trim();
        return v.isEmpty() ? null : v;
    }
}

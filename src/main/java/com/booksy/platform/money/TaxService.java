package com.booksy.platform.money;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * VAT. There was no tax rate anywhere in this system, which is fine until a salon
 * registers and then is not fine at all.
 *
 * <p>It lives in the platform kernel rather than in the payment module because the till,
 * the invoice and the customer app's checkout all have to agree on the same arithmetic,
 * and they are in three different modules.
 *
 * <p>Two settings decide everything: the rate, and whether the prices a salon types into
 * its menu already include it. Gross-inclusive is the European default — the customer
 * pays the number on the wall and the tax is extracted from it — so that is the default
 * here. Getting the direction wrong misstates every invoice by the rate, silently, which
 * is why {@code prices_include_tax} is a stored column rather than an assumption.
 */
@Service
public class TaxService {

    /** Money is rounded to two places at every boundary; tax is where a lost cent shows. */
    private static final int SCALE = 2;
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final JdbcTemplate jdbc;

    public TaxService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** A salon's tax settings, resolved once and passed around rather than re-queried per line. */
    public record TaxProfile(BigDecimal ratePercent, boolean pricesIncludeTax, String taxNumber) {

        public boolean charges() {
            return ratePercent != null && ratePercent.signum() > 0;
        }
    }

    /** The split of one amount into what the salon keeps and what the tax office gets. */
    public record TaxSplit(BigDecimal net, BigDecimal tax, BigDecimal gross, BigDecimal ratePercent) {}

    public TaxProfile profileFor(long businessId) {
        try {
            TaxProfile p = jdbc.queryForObject(
                    "SELECT tax_rate, prices_include_tax, tax_number FROM businesses WHERE id = ?",
                    (rs, n) -> new TaxProfile(
                            rs.getBigDecimal("tax_rate"),
                            rs.getBoolean("prices_include_tax"),
                            rs.getString("tax_number")),
                    businessId);
            // Null is "could not read it" too; callers dereference the profile straight away.
            return p != null ? p : new TaxProfile(BigDecimal.ZERO, true, null);
        } catch (Exception e) {
            // A salon that cannot be read charges no tax rather than failing the sale.
            return new TaxProfile(BigDecimal.ZERO, true, null);
        }
    }

    /**
     * The rate for one line. A service may override the salon's rate — a salon selling
     * both treatments and retail sometimes has to — and null means "use the salon's".
     */
    public BigDecimal rateForService(TaxProfile profile, Long serviceId) {
        if (serviceId == null) {
            return safeRate(profile.ratePercent());
        }
        BigDecimal override = jdbc.query(
                "SELECT tax_rate FROM services WHERE id = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : null, serviceId);
        return override != null ? override : safeRate(profile.ratePercent());
    }

    /**
     * Split an amount at a rate.
     *
     * @param amount           the money as the salon thinks of it — gross when its prices
     *                         include tax, net when they do not.
     * @param pricesIncludeTax which of those two {@code amount} is.
     */
    public static TaxSplit split(BigDecimal amount, BigDecimal ratePercent, boolean pricesIncludeTax) {
        BigDecimal value = amount != null ? amount : BigDecimal.ZERO;
        BigDecimal rate = safeRate(ratePercent);

        if (rate.signum() == 0) {
            BigDecimal flat = value.setScale(SCALE, RoundingMode.HALF_UP);
            return new TaxSplit(flat, BigDecimal.ZERO.setScale(SCALE), flat, rate);
        }

        if (pricesIncludeTax) {
            // gross = net * (1 + r)  →  net = gross / (1 + r). Divide first, then subtract,
            // so tax and net always add back up to exactly the gross the customer paid.
            BigDecimal divisor = BigDecimal.ONE.add(rate.divide(HUNDRED, 6, RoundingMode.HALF_UP));
            BigDecimal gross = value.setScale(SCALE, RoundingMode.HALF_UP);
            BigDecimal net = gross.divide(divisor, SCALE, RoundingMode.HALF_UP);
            return new TaxSplit(net, gross.subtract(net), gross, rate);
        }

        BigDecimal net = value.setScale(SCALE, RoundingMode.HALF_UP);
        BigDecimal tax = net.multiply(rate).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
        return new TaxSplit(net, tax, net.add(tax), rate);
    }

    /** Convenience: split using the salon's own settings. */
    public TaxSplit splitFor(long businessId, BigDecimal amount) {
        TaxProfile profile = profileFor(businessId);
        return split(amount, profile.ratePercent(), profile.pricesIncludeTax());
    }

    private static BigDecimal safeRate(BigDecimal rate) {
        return rate != null && rate.signum() > 0 ? rate : BigDecimal.ZERO;
    }
}

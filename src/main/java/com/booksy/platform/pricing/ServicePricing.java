package com.booksy.platform.pricing;

/**
 * What a service costs today, once the salon's offer is applied.
 *
 * One expression, in the kernel, because four places price a service and they have to
 * agree: the customer app's booking, the salon's own calendar, the till, and the public
 * menu. A discount that showed on the card and then charged the full price at the counter
 * would be worse than having no discounts at all.
 *
 * SQL rather than Java on purpose — every one of those callers is already reading the row
 * from the database, and pricing it there means there is no window where one of them has
 * the old number.
 */
public final class ServicePricing {

    private ServicePricing() {}

    /**
     * The payable price of {@code services} aliased as {@code s}.
     *
     * Rounded to whole units: a salon offering 15% off 179 wants 152, and no till in this
     * product deals in fractions. The window is checked here rather than by the caller, so
     * an offer that has ended stops discounting on its own.
     */
    public static final String PAYABLE_PRICE = """
            CASE WHEN s.discount_percent IS NOT NULL
                      AND (s.discount_starts_on IS NULL OR s.discount_starts_on <= CURRENT_DATE)
                      AND (s.discount_ends_on   IS NULL OR s.discount_ends_on   >= CURRENT_DATE)
                 THEN round(s.price * (100 - s.discount_percent) / 100)
                 ELSE s.price END""";

    /** The same, for a query that does not alias the table. */
    public static final String PAYABLE_PRICE_UNALIASED = PAYABLE_PRICE.replace("s.", "");
}

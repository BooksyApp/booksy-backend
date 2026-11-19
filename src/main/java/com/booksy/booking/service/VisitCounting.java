package com.booksy.booking.service;

/**
 * FG-W3-01: a package visit is stored as one appointment per step and person, but it is ONE
 * booking. Booking COUNTS take only the lead segment of a package ({@code package_lead}); every
 * other appointment counts as itself. Revenue is never filtered with this: each segment carries
 * its own share of the price, so summing all of them already counts the money once.
 */
public final class VisitCounting {

    private VisitCounting() {}

    /** Row predicate for tables without an alias. */
    public static final String ONCE = "(package_service_id IS NULL OR package_lead)";

    /** Row predicate for appointments aliased {@code a}. */
    public static final String ONCE_A = "(a.package_service_id IS NULL OR a.package_lead)";

    /** {@code COUNT(*)} that counts each visit once. */
    public static final String COUNT = "COUNT(*) FILTER (WHERE " + ONCE + ")";

    /** {@code COUNT(*) FILTER (WHERE <cond>)} that counts each visit once. */
    public static String countWhere(String cond) {
        return "COUNT(*) FILTER (WHERE (" + cond + ") AND " + ONCE + ")";
    }
}

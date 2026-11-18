package com.booksy.growth.api;

/**
 * #307: whether a client may book online at a business.
 *
 * The booking module can call {@link #onlineBookingBlocked} before accepting a
 * customer booking. Not wired into CustomerBookingService yet (that service was
 * refactored in #72) — the contract is here so it is a one-line follow-up.
 */
public interface BookingEligibilityApi {

    /** True when the client (by email) has too many recent no-shows at this business. */
    boolean onlineBookingBlocked(long businessId, String clientEmail);

    /** FG-W2-06: the salon blocked this client (with a reason) — no online booking at this salon. */
    boolean clientBlocked(long businessId, String clientEmail);
}

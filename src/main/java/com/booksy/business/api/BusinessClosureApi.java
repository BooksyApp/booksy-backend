package com.booksy.business.api;

import java.util.List;

/**
 * Closing a salon at its owner's request (account deletion from the app, Apple 5.1.1(v)).
 *
 * It reuses the admin suspension, the one way a salon is taken off booqi today: it leaves
 * the marketplace and the app's own booking check refuses new bookings. Nothing is deleted:
 * past appointments, sales and invoices are the salon's legal record.
 */
public interface BusinessClosureApi {

    /** The salons this user owns ({@code businesses.owner_id}), oldest first; empty for none. */
    List<OwnedBusiness> ownedBy(long userId);

    /**
     * Suspend the salon and turn online booking off. Idempotent: a salon already suspended
     * keeps its original suspension time and reason.
     *
     * @return false when there is no such salon
     */
    boolean closeByOwner(long businessId, String reason);

    record OwnedBusiness(long id, String name) {}
}

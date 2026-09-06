package com.booksy.invitation.api;

/**
 * #55: the only way another module may create an invitation. `staff` and `booking`
 * both need it — staff for "add and send invite", booking for "add client and invite" —
 * and ArchUnit forbids either from reaching into {@code com.booksy.invitation} directly.
 */
public interface InvitationApi {

    /**
     * Invite someone to a business, if there is an address to invite them at.
     *
     * @return the new invitation id, or {@code null} when {@code email} is blank or the
     *         invitation could not be created. Never throws: the caller has already
     *         created the staff or client record and must not have that rolled back
     *         because an invitation failed.
     */
    Long inviteToBusiness(Long businessId, String email, String name, String invitedByUserId);
}

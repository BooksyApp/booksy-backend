package com.booksy.staff.api;

import java.util.Map;

/** Back-office access to the salon's own team-invite flow (same service the salon panel uses). */
public interface StaffInviteApi {

    /**
     * (Re)issues the invitation for one team member: earlier links stop working, a new 7-day link is mailed.
     * Throws a 400 when the member has no e-mail and a 409 when they already have an account.
     *
     * @return the result map of the salon-side invite (sent, status, sentAt, expiresAt)
     */
    Map<String, Object> inviteStaff(long staffId);
}

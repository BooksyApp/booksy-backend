package com.booksy.staff.api;

/**
 * The link between a team-member row ({@code staff.user_id}) and a sign-in account.
 *
 * Unlinking keeps the staff row (the salon's history names who did each appointment) but
 * the account can no longer open that salon, and the salon can invite someone to the row.
 */
public interface TeamLoginApi {

    /** Unlink this account from every salon it is a team member of. @return rows unlinked */
    int unlinkUser(long userId);

    /** Unlink every team member's account from this salon. @return rows unlinked */
    int unlinkBusiness(long businessId);
}

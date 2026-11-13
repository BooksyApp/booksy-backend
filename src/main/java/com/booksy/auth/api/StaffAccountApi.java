package com.booksy.auth.api;

/**
 * The sign-in account behind a salon's team member: what the staff module needs from auth
 * to turn an emailed invitation into someone who can open the salon manager.
 */
public interface StaffAccountApi {

    /** The account registered with this email, or null. */
    Account find(String email);

    /** True when this is the account's password (and the account is usable). */
    boolean passwordMatches(String email, String password);

    /**
     * A new account for a team member: role STAFF, signed in to this salon.
     *
     * @return the new user id
     */
    long createStaffAccount(String email, String firstName, String lastName, String password, long businessId);

    record Account(long id, String email, String role) {}
}

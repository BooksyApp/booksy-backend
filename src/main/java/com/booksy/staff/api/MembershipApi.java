package com.booksy.staff.api;

import java.util.List;

/**
 * MULTI-ROLE (2026-12): which salons an account belongs to, as the tenant filter already trusts it:
 * {@code businesses.owner_id} plus active {@code staff.user_id} rows. There is no separate membership table.
 * Published so {@code auth} can answer "contexts" without reaching into {@code staff.service}.
 */
public interface MembershipApi {

    /** A salon this account can open. relation OWNER (owns it, or is on its built-in Owner role) or TEAM. */
    record Salon(long businessId, String name, String relation, String roleName, List<String> permissions) {}

    /** An open team invitation addressed to the account's email. {@code id} is not the secret token. */
    record PendingInvite(long inviteId, long businessId, String salonName) {}

    /** Owned salons first (oldest first), then team salons. Active salons only. */
    List<Salon> salons(long userId);

    /** True when the account owns a salon. */
    boolean ownsSalon(long userId);

    /** Owns a salon, or has an active staff row. */
    boolean hasSalonAccess(long userId);

    /** Open (not accepted, revoked or expired) invitations to this email. */
    List<PendingInvite> pendingInvites(String email);

    /**
     * Accept an invitation while signed in. The invitation's email must equal {@code accountEmail}
     * (a forwarded link cannot be used by someone else). Throws a ResponseStatusException otherwise.
     *
     * @return the salon joined
     */
    PendingInvite acceptInvite(long inviteId, long userId, String accountEmail);
}

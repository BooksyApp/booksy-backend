package com.booksy.auth.dto;

import java.util.List;

/**
 * MULTI-ROLE: what one account can be. Every non-admin account is a customer; {@code salons} are the salons it can
 * open (owner or team), {@code pendingInvites} team invitations addressed to its email. {@code pastSalons} is
 * reserved (always empty until the left-at stamp ships). Nullable: none of the fields; lists are never null.
 */
public record ContextsResponse(
        boolean customer,
        List<Salon> salons,
        List<Salon> pastSalons,
        List<PendingInvite> pendingInvites,
        boolean canOpenSalon,
        String app   // the app of the token that asked: web | hub | admin
) {
    /** relation: OWNER | TEAM. permissions is empty for an owner (everything). */
    public record Salon(Long businessId, String name, String relation, String roleName, List<String> permissions) {}

    /** inviteId is for POST /api/auth/invites/{inviteId}/accept; it is not the emailed secret. */
    public record PendingInvite(Long inviteId, Long businessId, String salonName) {}

    /** The short form carried by sign-in responses. */
    public record Summary(boolean customer, int salonCount, int pendingInviteCount, boolean canOpenSalon) {}
}

package com.booksy.invitation;

import jakarta.validation.constraints.Size;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #72: typed body for {@code POST /api/invitations}, replacing the raw
 * {@code Map<String,Object>}. Keys and coercion match the previous behaviour —
 * {@code businessId} still accepts a JSON string or number, {@code expiresAt} is
 * still a {@code "yyyy-MM-dd HH:mm:ss"} string parsed with {@link java.sql.Timestamp#valueOf},
 * {@code referralCode} still defaults to a random 8-char code when absent, and
 * {@code invitedBy} is only honoured for identity-less internal/admin calls (#83).
 * The {@code @Size} caps mirror the {@code invitations} column widths (an over-long
 * value used to surface as a 500 from Postgres; it is now a 400).
 */
public record InvitationCreateRequest(
        @IdOf(PublicIdKind.BUSINESS) Long businessId,
        @Size(max = 255) String clientEmail,
        @Size(max = 255) String clientName,
        @Size(max = 100) String referralCode,
        String message,
        String expiresAt,
        Long invitedBy
) {
}

package com.booksy.auth.dto;

import jakarta.validation.constraints.Size;

/** POST /api/auth/me/salon: an existing account opens a salon of its own. */
public record OpenSalonRequest(
        @Size(max = 255) String businessName,
        @jakarta.validation.Valid RegisterRequest.Consent consent
) {}

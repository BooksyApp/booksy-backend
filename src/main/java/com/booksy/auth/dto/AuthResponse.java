package com.booksy.auth.dto;

public record AuthResponse(
        String accessToken,
        String refreshToken,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.USER) Long userId,
        String fullName,
        String email,
        String role,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,   // #113: the caller's primary business, or null if they own none yet
        String approvalStatus   // 2026-12-02: PENDING / APPROVED / REJECTED for salon accounts, null otherwise
) {
    /** The shape before salon approval (tests and old callers). */
    public AuthResponse(String accessToken, String refreshToken, Long userId, String fullName, String email, String role,
                        Long businessId) {
        this(accessToken, refreshToken, userId, fullName, email, role, businessId, null);
    }
}

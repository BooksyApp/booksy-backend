package com.booksy.auth.dto;

public record AuthResponse(
        String accessToken,
        String refreshToken,
        Long userId,
        String fullName,
        String email,
        String role,
        Long businessId   // #113: the caller's primary business, or null if they own none yet
) {}

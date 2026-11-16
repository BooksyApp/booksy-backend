package com.booksy.auth.dto;

public record ValidateResponse(
        boolean valid,
        UserInfo user
) {
    public record UserInfo(
            @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.USER) Long id,
            String email,
            String fullName,
            String role
    ) {}
}

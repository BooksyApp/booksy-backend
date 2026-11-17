package com.booksy.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank(message = "Email or phone is required") String emailOrPhone,

        @NotBlank(message = "Password is required") String password,

        // ISO: which booqi app is signing in (web | hub | admin). Optional so an older client
        // still signs in; its token is then issued for the account's own app anyway.
        String app
) {
    public LoginRequest(String emailOrPhone, String password) {
        this(emailOrPhone, password, null);
    }
}

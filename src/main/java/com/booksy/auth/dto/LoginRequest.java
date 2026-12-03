package com.booksy.auth.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank(message = "Email or phone is required") String emailOrPhone,

        @NotBlank(message = "Password is required") String password,

        // ISO: which booqi app is signing in (web | hub | admin). Optional so an older client
        // still signs in; its token is then issued for the account's own app anyway.
        String app,

        // MULTI-ROLE: capabilities of this build, e.g. "multiContext" (it can show a "no salon yet" screen, so a
        // customer account may sign in to the salon app). Absent on older builds.
        java.util.List<String> caps
) {
    public LoginRequest(String emailOrPhone, String password, String app) {
        this(emailOrPhone, password, app, null);
    }

    public LoginRequest(String emailOrPhone, String password) {
        this(emailOrPhone, password, null, null);
    }
}

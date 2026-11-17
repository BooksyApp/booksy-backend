package com.booksy.auth.dto;

/** Body of POST /api/public/auth/oauth/{provider}. Names are only used when an account is created. */
public record OAuthRequest(String idToken, String firstName, String lastName, String app) {
    public OAuthRequest(String idToken, String firstName, String lastName) {
        this(idToken, firstName, lastName, null);
    }
}

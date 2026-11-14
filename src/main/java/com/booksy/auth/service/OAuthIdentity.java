package com.booksy.auth.service;

/** What a verified provider ID token tells us about the person. */
public record OAuthIdentity(String provider, String subject, String email, String givenName, String familyName) {}

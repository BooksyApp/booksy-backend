package com.booksy.auth.api;

/** Sends the "set your password" link to an account, for the other modules that create accounts (admin invites). */
public interface AccountRecoveryApi {
    void sendPasswordSetup(String email);
}

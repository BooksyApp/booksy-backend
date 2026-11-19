package com.booksy.auth.service;

import org.springframework.stereotype.Service;

import com.booksy.auth.api.AccountRecoveryApi;

@Service
public class AccountRecoveryApiImpl implements AccountRecoveryApi {

    private final PasswordResetService resets;

    public AccountRecoveryApiImpl(PasswordResetService resets) {
        this.resets = resets;
    }

    @Override
    public void sendPasswordSetup(String email) {
        resets.request(email);
    }
}

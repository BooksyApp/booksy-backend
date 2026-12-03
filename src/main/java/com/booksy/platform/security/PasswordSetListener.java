package com.booksy.platform.security;

/**
 * Told when an account's password was set through a reset (emailed link or emailed code). Lets a module that
 * hands out accounts without a password (assisted onboarding) learn that the owner has taken it over,
 * without {@code auth} knowing about that module.
 */
public interface PasswordSetListener {

    void onPasswordSet(long userId);
}

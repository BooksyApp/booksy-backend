package com.booksy.platform.settings;

import java.util.Map;

/**
 * Raised when an account would be created while the admin has closed sign-ups. Answered as
 * 403 with code SIGNUPS_CLOSED and a friendly message in each language, so every client can
 * show something human without parsing English.
 */
public class SignupsClosedException extends RuntimeException {

    public static final String CODE = "SIGNUPS_CLOSED";

    private final boolean business;

    public SignupsClosedException(boolean business) {
        super(business
                ? "New salon sign-ups are paused right now. Please try again later."
                : "New sign-ups are paused right now. Please try again later.");
        this.business = business;
    }

    public Map<String, String> messages() {
        return business
                ? Map.of(
                        "az", "Salon qeydiyyatı müvəqqəti bağlıdır. Zəhmət olmasa bir az sonra yenidən cəhd edin.",
                        "en", "New salon sign-ups are paused right now. Please try again later.",
                        "ru", "Регистрация новых салонов временно закрыта. Пожалуйста, попробуйте позже.")
                : Map.of(
                        "az", "Qeydiyyat müvəqqəti bağlıdır. Zəhmət olmasa bir az sonra yenidən cəhd edin.",
                        "en", "New sign-ups are paused right now. Please try again later.",
                        "ru", "Регистрация временно закрыта. Пожалуйста, попробуйте позже.");
    }
}

package com.booksy.growth.api;

/**
 * Android closed test: other modules hand over the email of someone just invited to the app, so it is already on
 * the tester list when they tap the Play Store link. Never throws; sends no email.
 */
public interface AndroidTesterApi {

    /**
     * Quietly records {@code email} as a PENDING tester for {@code app} (BUSINESS or CUSTOMER) when that app has no
     * opt-in link set; with an opt-in link nothing is stored. {@code source}: STAFF_INVITE, OWNER or OTHER.
     */
    void queueQuietly(String email, String name, String app, String source);
}

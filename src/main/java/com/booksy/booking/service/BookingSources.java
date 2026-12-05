package com.booksy.booking.service;

import java.util.Locale;
import java.util.Set;

/**
 * R02: which channel an online booking came through. The value comes from the client, so it is
 * untrusted: only the allowlisted channels are stored, anything else (missing, unknown, forged)
 * falls back to the generic "web" every online booking had before (older customer-app builds included).
 */
public final class BookingSources {

    /** The web booking came from booqi's own marketplace (search, home, category pages). */
    public static final String WEB_MARKETPLACE = "web_marketplace";
    /** The salon's own link (website, Instagram bio). */
    public static final String WEB_LINK = "web_link";
    /** A scan of the salon's QR code. */
    public static final String QR = "qr";
    /** The booking button the salon put on its own website (the embed widget). */
    public static final String WIDGET = "widget";
    /** The booqi customer mobile app (iOS / Android). */
    public static final String APP_IOS = "app_ios";
    public static final String APP_ANDROID = "app_android";
    public static final String WEB = "web";

    private static final Set<String> CUSTOMER = Set.of(WEB_MARKETPLACE, WEB_LINK, QR, WIDGET, APP_IOS, APP_ANDROID);

    private BookingSources() {}

    public static String customer(String raw) {
        if (raw == null) return WEB;
        String v = raw.trim().toLowerCase(Locale.ROOT);
        return CUSTOMER.contains(v) ? v : WEB;
    }
}

package com.booksy.growth.funnel;

import java.util.Locale;

/**
 * Coarse user-agent families for the anonymous beacon. Only the family labels leave this class: the user-agent
 * string itself is never stored.
 */
public final class UaFamily {

    private UaFamily() {}

    public record Parsed(String os, String browser, String deviceType) {}

    public static Parsed parse(String userAgent) {
        if (userAgent == null || userAgent.isBlank()) return new Parsed(null, null, null);
        String u = userAgent.toLowerCase(Locale.ROOT);
        String os;
        if (u.contains("iphone") || u.contains("ipad") || u.contains("ipod")) os = "iOS";
        else if (u.contains("android")) os = "Android";
        else if (u.contains("windows")) os = "Windows";
        else if (u.contains("mac os x") || u.contains("macintosh")) os = "macOS";
        else os = "other";

        String browser;
        if (u.contains("edg/") || u.contains("edga/") || u.contains("edgios/")) browser = "Edge";
        else if (u.contains("opr/") || u.contains("opera")) browser = "Opera";
        else if (u.contains("samsungbrowser")) browser = "Samsung";
        else if (u.contains("firefox/") || u.contains("fxios/")) browser = "Firefox";
        else if (u.contains("instagram") || u.contains("fban") || u.contains("fbav")) browser = "In-app";
        else if (u.contains("chrome/") || u.contains("crios/")) browser = "Chrome";
        else if (u.contains("safari/")) browser = "Safari";
        else browser = "other";

        String type;
        if (u.contains("ipad") || (u.contains("android") && !u.contains("mobile"))) type = "tablet";
        else if (u.contains("mobi") || u.contains("iphone") || u.contains("android")) type = "mobile";
        else type = "desktop";
        return new Parsed(os, browser, type);
    }
}

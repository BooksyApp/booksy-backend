package com.booksy.platform.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Labels a client IP as a known crawler / reviewer network. The label is all that is ever stored:
 * the IP itself is used here and dropped. Google = 192.178.0.0/15 and 66.249.64.0/19 (Googlebot, Play
 * pre-launch tests); Apple = 17.0.0.0/8 (App Review). IPv4 only; anything else is OTHER.
 */
public final class IpOrigin {

    public static final String GOOGLE = "GOOGLE";
    public static final String APPLE = "APPLE";
    public static final String OTHER = "OTHER";
    /** Set by hand / migration only (own devices, reviewers); never assigned by {@link #label}. */
    public static final String TEST = "TEST";

    private IpOrigin() {}

    public static String label(String ip) {
        long a = ipv4(ip);
        if (a < 0) return OTHER;
        if (in(a, "192.178.0.0", 15) || in(a, "66.249.64.0", 19)) return GOOGLE;
        if (in(a, "17.0.0.0", 8)) return APPLE;
        return OTHER;
    }

    /** First X-Forwarded-For hop when trusted (behind our proxy), else the TCP peer. */
    public static String clientIp(HttpServletRequest r, boolean trustForwardedFor) {
        if (r == null) return null;
        String xff = trustForwardedFor ? r.getHeader("X-Forwarded-For") : null;
        if (xff != null && !xff.isBlank()) {
            int c = xff.indexOf(',');
            return (c > 0 ? xff.substring(0, c) : xff).trim();
        }
        return r.getRemoteAddr();
    }

    private static boolean in(long addr, String net, int bits) {
        long mask = (0xFFFFFFFFL << (32 - bits)) & 0xFFFFFFFFL;
        return (addr & mask) == (ipv4(net) & mask);
    }

    /** Dotted-quad to a 32-bit value, or -1 when it is not one (no DNS lookup ever). */
    static long ipv4(String ip) {
        if (ip == null) return -1;
        String[] p = ip.trim().split("\\.", -1);
        if (p.length != 4) return -1;
        long v = 0;
        for (String s : p) {
            if (s.isEmpty() || s.length() > 3) return -1;
            int n;
            try {
                n = Integer.parseInt(s);
            } catch (NumberFormatException e) {
                return -1;
            }
            if (n < 0 || n > 255) return -1;
            v = (v << 8) | n;
        }
        return v;
    }
}

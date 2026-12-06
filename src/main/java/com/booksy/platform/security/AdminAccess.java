package com.booksy.platform.security;

import java.util.Locale;
import java.util.Set;

/**
 * What each back-office access level may do. Pure rules, no I/O, enforced server-side by
 * {@link AdminAccessInterceptor} on every /api/admin/** request; the admin app only mirrors it.
 *
 * <ul>
 *   <li>FULL: everything.</li>
 *   <li>OPERATOR: read-only. Every GET except exports of personal data.</li>
 *   <li>SUPPORT: reads customer-facing data (not money, settings, keys, audit, admins) and may
 *       answer tickets, work cases and notes, unlock a sign-in or mark an email verified.</li>
 * </ul>
 */
public final class AdminAccess {

    public static final String FULL = "FULL";
    public static final String OPERATOR = "OPERATOR";
    public static final String SUPPORT = "SUPPORT";
    public static final Set<String> LEVELS = Set.of(FULL, OPERATOR, SUPPORT);

    private static final String PREFIX = "/api/admin";

    private AdminAccess() {}

    public static String normalise(String level) {
        String l = level == null ? FULL : level.trim().toUpperCase(Locale.ROOT);
        return LEVELS.contains(l) ? l : null;
    }

    /** Personal data leaves the system, or someone else's session is taken: full admins only. */
    private static boolean fullOnlyRead(String p) {
        return p.matches("^/users/[^/]+/export$") || p.contains("/impersonat");
    }

    private static final Set<String> SUPPORT_HIDDEN = Set.of(
            "/settings", "/billing", "/integrations", "/finance", "/payouts", "/admins", "/audit", "/security",
            "/pricing", "/maintenance", "/notification-templates", "/content", "/subscriptions", "/promotions", "/payments");

    public static boolean allowed(String level, String method, String fullPath) {
        String lvl = level == null ? FULL : level;
        if (FULL.equals(lvl)) return true;
        String p = fullPath.startsWith(PREFIX) ? fullPath.substring(PREFIX.length()) : fullPath;
        boolean read = method.equals("GET") || method.equals("HEAD") || method.equals("OPTIONS");
        if (fullOnlyRead(p)) return false;
        // Acquisition funnel: growth numbers for the founder's team, FULL admins only.
        if (p.equals("/funnel") || p.startsWith("/funnel/") || p.equals("/analytics") || p.startsWith("/analytics/")) return false;
        // Channel attribution, short links and the SEO check belong to the same growth numbers: FULL admins only.
        if (p.equals("/attribution") || p.startsWith("/attribution/") || p.equals("/short-links") || p.startsWith("/short-links/")
                || p.equals("/seo") || p.startsWith("/seo/")) return false;
        // Ops platform: people cards with personal data, one-click account fixes and alert channels: FULL admins only.
        if (p.equals("/people") || p.startsWith("/people/") || p.equals("/alerts") || p.startsWith("/alerts/")
                || p.equals("/alert-settings")) return false;
        // Deleting a salon: what would go and what blocks it is for FULL admins only (the delete itself is a write).
        if (p.matches("^/businesses/[^/]+/delete-preview/?$")) return false;
        // Team members list names, emails and phones across all salons: FULL admins only.
        if (p.equals("/staff") || p.startsWith("/staff/")) return false;
        // Channel overrides decide how a salon's customers are reached (and what it costs): FULL admins only, reads included.
        if (p.matches("^/businesses/[^/]+/notification-channels/?$")) return false;
        // Android tester requests list people's emails and mail them: FULL admins only.
        if (p.equals("/android-testers") || p.startsWith("/android-testers/")) return false;
        // Salon pipeline: who we are recruiting, their contacts and notes: FULL admins only, reads included.
        if (p.equals("/pipeline") || p.startsWith("/pipeline/")) return false;
        // Assisted onboarding creates accounts and mails owners, and lists their emails: FULL admins only.
        if (p.equals("/assisted-salons") || p.startsWith("/assisted-salons/")) return false;
        // Unified inbox: any admin may read; every action is re-checked per type against the old page's own rule (InboxService).
        if (p.equals("/inbox") || p.startsWith("/inbox/")) return read || method.equals("POST");
        // The salon-lead inbox is the one thing OPERATOR may also work (status, notes, follow-up).
        if (OPERATOR.equals(lvl)) return read || (!p.equals("/salon-leads/test-email") && (p.equals("/salon-leads") || p.startsWith("/salon-leads/")));
        if (SUPPORT.equals(lvl)) {
            if (read) return SUPPORT_HIDDEN.stream().noneMatch(h -> p.equals(h) || p.startsWith(h + "/"));
            if (p.startsWith("/support/") || p.equals("/review-reports") || p.startsWith("/review-reports/") || p.equals("/notes") || p.startsWith("/notes/")) return true;
            if (p.equals("/cases") || p.startsWith("/cases/")) {
                return !p.endsWith("/clawback-referral") && !p.endsWith("/block-account");
            }
            return p.matches("^/users/[^/]+/(unlock|verify-email)$");
        }
        return false;
    }
}

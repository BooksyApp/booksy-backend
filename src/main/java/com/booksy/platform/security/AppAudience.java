package com.booksy.platform.security;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.jsonwebtoken.Claims;

/**
 * ISO-01..05 (role isolation, 2026-11-17): every access token is issued for exactly one app,
 * named in its {@code aud} next to the API audience, and each route group accepts only its app.
 *
 * <ul>
 *   <li>{@code web}: customers (booqi-web, the customer app)</li>
 *   <li>{@code hub}: salon owners and their team (salon-hub)</li>
 *   <li>{@code admin}: booqi ops (booqi-admin)</li>
 * </ul>
 *
 * The app a token is issued for is chosen at sign-in ({@link #eligible}); {@link #forRole} is only the
 * account's native app (error codes, very old clients that send no app, tokens with no app in the aud).
 */
public final class AppAudience {

    public static final String WEB = "web";
    public static final String HUB = "hub";
    public static final String ADMIN = "admin";

    private static final Set<String> APPS = Set.of(WEB, HUB, ADMIN);
    private static final Set<String> ANY = APPS;
    private static final Set<String> ONLY_WEB = Set.of(WEB);
    private static final Set<String> ONLY_HUB = Set.of(HUB);
    private static final Set<String> ONLY_ADMIN = Set.of(ADMIN);
    private static final Set<String> WEB_OR_HUB = Set.of(WEB, HUB);
    /** No signed-in app: the route is open to something other than a sign-in token. */
    private static final Set<String> NONE = Set.of();

    private AppAudience() {}

    /** The app an account of this role signs in to; null for an unknown role. */
    public static String forRole(String role) {
        if (role == null) return null;
        return switch (role.toUpperCase(Locale.ROOT)) {
            case "CUSTOMER" -> WEB;
            case "BUSINESS_OWNER", "STAFF" -> HUB;
            case "ADMIN" -> ADMIN;
            default -> null;
        };
    }

    /**
     * MULTI-ROLE (2026-12): may this account sign in to, or switch to, {@code app}? An account is no longer one
     * role: every non-admin account is a customer, and also a salon person when it owns a salon, is on a team,
     * has a pending team invitation, or the (new) client says it handles several contexts.
     *
     * @param role         {@code users.role}, now legacy (ADMIN vs not, and the native owner/staff accounts)
     * @param salonAccess  owns at least one salon, or has an active staff row, or a pending invitation
     * @param multiContext the client sent the {@code multiContext} capability (a build that shows the no-salon screen)
     */
    public static boolean eligible(String role, boolean salonAccess, boolean multiContext, String app) {
        if (role == null || app == null) return false;
        String r = role.toUpperCase(Locale.ROOT);
        boolean admin = "ADMIN".equals(r);
        return switch (app) {
            case ADMIN -> admin;
            case WEB -> !admin;
            case HUB -> !admin && ("BUSINESS_OWNER".equals(r) || "STAFF".equals(r) || salonAccess || multiContext);
            default -> false;
        };
    }

    /** A client-sent app name, lower-cased; null when blank; IllegalArgumentException when unknown. */
    public static String parse(String app) {
        if (app == null || app.isBlank()) return null;
        String a = app.trim().toLowerCase(Locale.ROOT);
        if (APPS.contains(a)) return a;
        String canonical = CLIENT_APP_NAMES.get(a);
        if (canonical == null) throw new IllegalArgumentException("Unknown app");
        return canonical;
    }

    /**
     * Per-platform client app names (lower-cased) -> audience. The two typo spellings the founder
     * first wrote are kept as silent aliases.
     */
    private static final Map<String, String> CLIENT_APP_NAMES = Map.ofEntries(
            Map.entry("web_customer", WEB),
            Map.entry("android_customer", WEB),
            Map.entry("ios_customer", WEB),
            Map.entry("andriod_customer", WEB),
            Map.entry("ios_cutomer", WEB),
            Map.entry("web_business", HUB),
            Map.entry("android_business", HUB),
            Map.entry("ios_business", HUB),
            Map.entry("super_admin", ADMIN),
            Map.entry("web_super_admin", ADMIN));

    /** The app this token was issued for: its aud entry, else (pre-change token) its role's app. */
    public static String of(Claims claims) {
        Set<String> aud = claims.getAudience();
        if (aud != null) {
            for (String a : aud) {
                if (APPS.contains(a)) return a;
            }
        }
        return forRole(claims.get("role", String.class));
    }

    /**
     * The apps allowed to call this (normalised) path. Default is hub only: a new route is closed
     * to customer and admin tokens until it is listed here.
     */
    public static Set<String> allowedFor(String method, String path) {
        // Sign-in, profile, password, logout, refresh: every app.
        if (under(path, "/api/auth")) return ANY;
        // The platform back office.
        if (under(path, "/api/admin") || under(path, "/actuator")
                || path.equals("/api/notifications/booking-event")) {
            return ONLY_ADMIN;
        }
        // FG-W5-11: the open API for a salon's own integrations. Callers hold an API key, not a
        // sign-in token, and ApiKeyAuthFilter is what authenticates them: no web, hub or admin
        // token is accepted here, and no API key is accepted anywhere else.
        if (under(path, "/api/v1/ext")) return NONE;
        // ADS-01: promotion measurement events are reported by the customer web (public route, so a token
        // is optional; a signed-in one must be a web token). Promotion reports are the salon panel's
        // (/api/businesses/{id}/promotion, the hub default below) and the back office's (/api/admin).
        if (under(path, "/api/public/promotions")) return ONLY_WEB;
        // Salon acquisition funnel: anonymous by design; a token that happens to ride along may be any app's.
        if (under(path, "/api/public/funnel")) return ANY;
        if (under(path, "/api/public/go")) return ANY;
        if (under(path, "/api/public/android-tester")) return ANY;
        // Customer surface.
        if (under(path, "/api/customer")) return ONLY_WEB;
        // The signed-in customer's own personalised reads (recommendations).
        if (under(path, "/api/me")) return ONLY_WEB;
        // Customer side of salon messaging (the salon side lives under /api/businesses).
        if (under(path, "/api/messaging")) return ONLY_WEB;
        if (under(path, "/api/reviews")) {
            // Reading reviews is shared (hub shows its own); writing one is a customer's act.
            return "GET".equalsIgnoreCase(method) ? WEB_OR_HUB : ONLY_WEB;
        }
        // Used by both apps, authorised in their services by the caller's own identity.
        if (under(path, "/api/support") || under(path, "/api/referral")) return WEB_OR_HUB;
        // Push subscriptions (customer's browser/app, or a staff member's browser).
        if (under(path, "/api/notifications/device-tokens")) return WEB_OR_HUB;
        // The signed-in person's own notification list and switches (InboxController reads the caller's
        // identity only): the customer's bell/list, the salon panel's own. Without this the customer's list
        // was a 403 and always looked empty.
        if (under(path, "/api/notifications/inbox") || path.equals("/api/notifications/preferences")) return WEB_OR_HUB;
        // Photo upload: salons upload portfolio/brand photos, customers attach photos to reviews.
        if ("POST".equalsIgnoreCase(method) && path.equals("/api/uploads")) return WEB_OR_HUB;
        if ("GET".equalsIgnoreCase(method) && under(path, "/api/business-hours/business")) return WEB_OR_HUB;
        // Everything else is the salon panel.
        return ONLY_HUB;
    }

    private static boolean under(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix + "/");
    }
}

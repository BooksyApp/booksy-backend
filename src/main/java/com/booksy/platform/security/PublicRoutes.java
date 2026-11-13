package com.booksy.platform.security;

/**
 * The single source of truth for which routes are reachable without authentication.
 *
 * Carried over verbatim from the api-gateway's AuthenticationGatewayFilter.isPublic().
 * Both {@link EdgeAuthenticationFilter} (which returns 401) and the Spring Security
 * chain consult this, so the two can never drift apart.
 */
public final class PublicRoutes {

    private PublicRoutes() {}

    private static final java.util.regex.Pattern FREE_TIMES = java.util.regex.Pattern.compile(
            "^/api/public/(studios|salons)/[^/]+(/services/[^/]+)?/(slots|availability)$");

    public static boolean isPublic(String method, String path) {
        // The /api/public/bookings alias for the admin BookingController was removed (#36):
        // nothing under it should be reachable, and definitely not anonymously.
        if (path.equals("/api/public/bookings") || path.startsWith("/api/public/bookings/")) {
            return false;
        }
        // Free times are for signed-in customers (product decision 2026-11-13; web and app
        // ask the customer to sign in before showing them). The salon, its services and
        // which team members are working that day stay public.
        if (FREE_TIMES.matcher(path).matches()) {
            return false;
        }
        // #111: enumerate exactly what is reachable under /api/public/** instead of a
        // blanket startsWith — a controller newly mapped there is authenticated by
        // default rather than silently anonymous. Keep this in lock-step with
        // SecurityConfig's /api/public/** matchers.
        boolean publicApi =
                ("POST".equalsIgnoreCase(method) && (
                        path.equals("/api/public/auth/register")
                     || path.equals("/api/public/auth/register/customer")
                     || path.equals("/api/public/auth/login")
                     // Allowed in SecurityConfig but missing here, so the edge filter
                     // answered 401 and nobody who had forgotten a password could reset it.
                     || path.equals("/api/public/auth/password/forgot")
                     || path.equals("/api/public/auth/password/reset")
                     // A team member setting up the account a salon invited them to.
                     || (path.startsWith("/api/public/staff-invites/") && path.endsWith("/accept"))
                     // #143: a promoted salon was opened. Browsing is anonymous, so a click
                     // rate that counted only signed-in taps would understate what the
                     // salon paid for. It writes one counter and reads nothing.
                     || (path.startsWith("/api/public/promotions/") && path.endsWith("/click"))))
             || ("GET".equalsIgnoreCase(method) && (
                        path.equals("/api/public/studios")
                     || path.startsWith("/api/public/staff-invites/")
                     || path.startsWith("/api/public/studios/")
                     // Uploaded photos shown on public pages (random-id file names).
                     || path.startsWith("/api/public/uploads/")
                     || path.startsWith("/api/public/salons/")
                     // salon-hub #56: address autocomplete on the signup wizard, which
                     // runs before the user has an account.
                     || path.startsWith("/api/public/geocode")
                     // The apps read this before anyone signs in: a client in maintenance
                     // mode has to find that out without an account, and a map needs a
                     // centre before it knows who is looking at it.
                     || path.equals("/api/public/platform")
                     // The salon categories the signup wizard and the customer app both
                     // offer — needed before anyone has an account.
                     || path.startsWith("/api/public/business-categories")
                     // #299: reading reviews / rating summaries is public salon info.
                     || path.startsWith("/api/reviews/")));

        boolean alwaysPublic = path.startsWith("/api/auth/")
                || publicApi
                || path.equals("/ws") || path.startsWith("/ws/")
                // Only the health probe is public (used by the container healthcheck);
                // other actuator endpoints (metrics/prometheus/mappings) stay closed.
                || path.equals("/actuator/health")
                || path.startsWith("/swagger-ui") || path.startsWith("/v3/api-docs")  // #154 API docs
                // Spring forwards here on any 4xx/5xx. If it were authenticated, a 400 on a
                // public endpoint would be re-denied as an empty 403, masking the real error.
                || path.equals("/error");
        if (alwaysPublic) return true;
        // Business hours are public salon info that the customer app displays while
        // browsing; only reads are open — writes stay owner-authenticated.
        if ("GET".equalsIgnoreCase(method) && path.startsWith("/api/business-hours/")) return true;
        // Stripe payment webhook: called server-to-server by Stripe with no JWT, so it
        // must be reachable without auth. It is protected by Stripe signature
        // verification (PaymentService.verifyWebhookEvent, which fails closed).
        if ("POST".equalsIgnoreCase(method) && path.equals("/api/payments/webhook")) return true;
        // #295: Stripe Billing webhook — same reasoning, protected by
        // SubscriptionWebhookService.verifyWebhookEvent (a distinct billing secret).
        if ("POST".equalsIgnoreCase(method) && path.equals("/api/subscriptions/webhook")) return true;
        // #284: a calendar-subscription URL — calendar apps can't send an Authorization
        // header when polling. Protected by the long random token in the path itself
        // (CalendarFeedService.feedForToken), not by JWT.
        if ("GET".equalsIgnoreCase(method) && path.startsWith("/api/calendar/feed/") && path.endsWith(".ics")) return true;
        return false;
    }
}

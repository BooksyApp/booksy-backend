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

    public static boolean isPublic(String method, String path) {
        // The /api/public/bookings alias for the admin BookingController was removed (#36):
        // nothing under it should be reachable, and definitely not anonymously.
        if (path.equals("/api/public/bookings") || path.startsWith("/api/public/bookings/")) {
            return false;
        }
        // #111: enumerate exactly what is reachable under /api/public/** instead of a
        // blanket startsWith — a controller newly mapped there is authenticated by
        // default rather than silently anonymous. Keep this in lock-step with
        // SecurityConfig's /api/public/** matchers.
        boolean publicApi =
                ("DELETE".equalsIgnoreCase(method) && path.startsWith("/api/public/studios/")
                        && path.contains("/holds/"))
             || ("POST".equalsIgnoreCase(method) && (
                        path.equals("/api/public/auth/register")
                     || path.equals("/api/public/auth/register/customer")
                     || path.equals("/api/public/auth/login")
                     || path.startsWith("/api/public/auth/oauth/")
                     // Allowed in SecurityConfig but missing here, so the edge filter
                     // answered 401 and nobody who had forgotten a password could reset it.
                     || path.equals("/api/public/auth/password/forgot")
                     || path.equals("/api/public/auth/password/reset")
                     || path.equals("/api/public/auth/password/reset-code")
                     || path.equals("/api/public/auth/email/verify")
                     || path.equals("/api/public/auth/email/resend")
                     // Unsubscribe link in a marketing email; guarded by its signed token.
                     || path.equals("/api/public/unsubscribe")
                     // SMS provider's STOP callback; guarded by a shared-secret header.
                     || path.equals("/api/public/sms/inbound")
                     // A-01: the hub trades a 60-second single-use code for an owner session.
                     || path.equals("/api/public/impersonation/exchange")
                     // UX-2: a five-minute slot hold taken before the customer has an account.
                     || (path.startsWith("/api/public/studios/") && path.endsWith("/holds"))
                     // One combined time search for a multi-service basket (read-only, a POST for the body).
                     || (path.startsWith("/api/public/studios/") && (path.endsWith("/basket/slots") || path.endsWith("/basket/slots/range")))
                     // Support without an account (the replies path is guarded by a signed token).
                     || path.equals("/api/public/support/tickets")
                     // First-20 salon invite: anonymous interest form (honeypot + per-IP cap).
                     || path.equals("/api/public/salon-interest")
                     // Salon acquisition funnel: anonymous app/landing steps (whitelisted, capped, no PII).
                     || path.equals("/api/public/funnel/events")
                     // Android closed test: anonymous tester request.
                     || path.equals("/api/public/android-tester")
                     || (path.startsWith("/api/public/support/tickets/") && path.endsWith("/replies"))
                     // A team member setting up the account a salon invited them to.
                     || (path.startsWith("/api/public/staff-invites/") && path.endsWith("/accept"))
                     // #143: a promoted salon was opened. Browsing is anonymous, so a click
                     // rate that counted only signed-in taps would understate what the
                     // salon paid for. It writes one counter and reads nothing.
                     || (path.startsWith("/api/public/promotions/") && path.endsWith("/click"))
                     // ADS-01: the web's batch of viewable impressions / signed clicks (tokens are the credential).
                     || path.equals("/api/public/promotions/events")
                     // FG-W4-02: a signed consent form, opened from the link in the booking (no login).
                     || (path.startsWith("/api/public/forms/") && path.endsWith("/answers"))
                     // FG-W6-04: the customer opens Stripe Checkout from a payment link (no login).
                     || (path.startsWith("/api/public/pay/") && path.endsWith("/checkout"))))
             || ("GET".equalsIgnoreCase(method) && (
                        path.startsWith("/api/public/support/tickets/")
                     || path.equals("/api/public/studios")
                     || path.startsWith("/api/public/staff-invites/")
                     // Assisted onboarding: whose salon the emailed set-password link is for.
                     || path.startsWith("/api/public/auth/assisted-claim/")
                     // The share link /r/<code>: is the code real, and whose is it.
                     || path.startsWith("/api/public/referral/")
                     // Short link on a flyer / QR code: counts the click, then a 302 to a path on the site.
                     || path.startsWith("/api/public/go/")
                     // FG-B-07: the tracked link in a campaign message (the signed token is the credential).
                     || path.startsWith("/api/public/campaign-click/")
                     || path.startsWith("/api/public/studios/")
                     // Uploaded photos shown on public pages (random-id file names).
                     || path.startsWith("/api/public/uploads/")
                     // Looks feed and stories rail (approved content only).
                     || path.equals("/api/public/looks") || path.startsWith("/api/public/looks/")
                     || path.equals("/api/public/stories")
                     || path.startsWith("/api/public/forms/")
                     // FG-W6-04: what a payment link shows before the customer pays.
                     || path.startsWith("/api/public/pay/")
                     || path.startsWith("/api/public/salons/")
                     // salon-hub #56: address autocomplete on the signup wizard, which
                     // runs before the user has an account.
                     || path.startsWith("/api/public/geocode")
                     // The apps read this before anyone signs in: a client in maintenance
                     // mode has to find that out without an account, and a map needs a
                     // centre before it knows who is looking at it.
                     || path.equals("/api/public/platform")
                     // First-visit language and market, by IP, before any account exists.
                     || path.equals("/api/public/geo")
                     // v1 pricing cards on /for-business.
                     || path.equals("/api/public/pricing")
                     || path.equals("/api/public/content")
                     // White-label: Caddy's certificate question and the web's host -> salon lookup.
                     || path.equals("/api/public/white-label/ask")
                     || path.equals("/api/public/white-label/resolve")
                     // Help center articles (customers and salons read them signed out too).
                     || path.equals("/api/public/help")
                     // A salon's own tracking ids for its public page (consent-gated in the web).
                     || path.startsWith("/api/public/integrations/")
                     // Search panel (2026-11-17): suggestions while typing and the city list.
                     || path.equals("/api/public/search/suggest")
                     || path.equals("/api/public/cities")
                     // The salon categories the signup wizard and the customer app both
                     // offer — needed before anyone has an account.
                     || path.startsWith("/api/public/business-categories")
                     // #299: reading reviews / rating summaries is public salon info.
                     || path.startsWith("/api/reviews/")));

        // FG-W5-11: the open API carries an API key, not a JWT. This only lets the request past the
        // JWT check of this filter; ApiKeyAuthFilter (inside the Spring Security chain) answers 401
        // without a valid key and SecurityConfig requires its ROLE_API_KEY, so it is never anonymous.
        if (path.equals("/api/v1/ext") || path.startsWith("/api/v1/ext/")) return true;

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

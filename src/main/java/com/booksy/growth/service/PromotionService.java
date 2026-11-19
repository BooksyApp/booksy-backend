package com.booksy.growth.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Salons paying to be seen (#128).
 *
 * <p>{@code businesses.featured_until} has done the displaying since V72 — a promoted salon
 * already sorts first and already carries a "Promoted" badge. What it could not do was be
 * sold: it is a timestamp an administrator sets, with no price, no buyer and no record of
 * what the salon got. This owns that half, and keeps the column in step so every existing
 * read stays correct without knowing this exists.
 *
 * <h2>Sold by the day, not by the slot</h2>
 * A salon sets a daily budget and a window. There is no inventory to run out of, so nobody
 * is ever turned away — what a rate buys simply depends on what everybody else is spending
 * that day, which the forecast says out loud before the salon commits.
 *
 * <p>That is the only shape in which "pay more, get more" is true. A flat fee buys a place
 * in a queue and doubling it buys the same place.
 *
 * <h2>How delivery is shared</h2>
 * More salons run than there are places to show them, so which ones appear changes from
 * request to request — any stable order gives one salon every impression while the rest pay
 * for none.
 *
 * <p>The order is by impressions <em>served per unit of budget</em>, lowest first: whoever
 * is furthest behind on what they paid for goes next. A salon on twice the rate reaches the
 * same ratio half as often, so it is picked about twice as much — which is what buying more
 * is supposed to mean. Ranking by raw impressions instead would serve everybody equally and
 * make the budget decorative.
 *
 * <p>Measured per day, because a budget is per day: yesterday's over-delivery is not
 * deducted from today.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PromotionService {

    private final JdbcTemplate jdbc;
    private final com.booksy.platform.payments.billing.BillingProvider billing;
    private final com.booksy.platform.payments.billing.BillingCustomers billingCustomers;
    private final com.booksy.platform.web.RedirectUrlValidator redirectUrls;
    private final com.booksy.platform.pricing.SalonPriceOverrides overrides;

    /** Surfaces a promotion can be shown on. Anything else is rejected rather than counted. */
    private static final List<String> SURFACES = List.of("home", "list", "search");

    // ----- what the platform sells -----

    /** Price, period and inventory, as the back office has them. Never throws. */
    public Map<String, Object> settings() {
        Map<String, String> raw = new LinkedHashMap<>();
        try {
            jdbc.queryForList(
                    "SELECT key, value FROM platform_settings WHERE key LIKE 'promotions.%'")
                    .forEach(r -> raw.put(String.valueOf(r.get("key")), String.valueOf(r.get("value"))));
        } catch (Exception e) {
            log.warn("Could not read promotion settings: {}", e.getMessage());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        // #142: on/off is a feature flag now, resolved per salon — see enabledFor.
        // Settings keep only the limits, which are the same for everybody.
        out.put("minDaily", decimal(raw.get("promotions.min_daily"), new BigDecimal("5")));
        out.put("maxDays", integer(raw.get("promotions.max_days"), 90));
        out.put("maxPerList", integer(raw.get("promotions.max_per_list"), 5));
        return out;
    }

    /**
     * Whether this salon may buy promotion, by feature flag.
     *
     * <p>Resolved the way every other flag is: the salon's own setting wins, then its
     * country's, then the global one. That is what makes it possible to open promotion to
     * one market, or to one salon being onboarded, without opening it to everybody — which
     * a single {@code promotions.enabled} boolean could not do.
     *
     * <p>Closed on failure. A flag that cannot be read is not permission to start charging.
     */
    public boolean enabledFor(long businessId) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT f.scope_type, f.enabled FROM feature_flags f "
                    + "WHERE f.flag_key = 'promotions' AND ("
                    + "  (f.scope_type = 'business' AND f.scope_id = ?::text) "
                    + "  OR (f.scope_type = 'country' AND f.scope_id = "
                    + "        (SELECT b.country_code FROM businesses b WHERE b.id = ?)) "
                    + "  OR f.scope_type = 'global')",
                    businessId, businessId);
            Boolean business = null;
            Boolean country = null;
            Boolean global = null;
            for (Map<String, Object> row : rows) {
                boolean on = Boolean.TRUE.equals(row.get("enabled"));
                switch (String.valueOf(row.get("scope_type"))) {
                    case "business" -> business = on;
                    case "country" -> country = on;
                    default -> global = on;
                }
            }
            if (business != null) return business;
            if (country != null) return country;
            return Boolean.TRUE.equals(global);
        } catch (Exception e) {
            log.warn("Could not resolve the promotions flag for {}: {}", businessId, e.getMessage());
            return false;
        }
    }

    /**
     * What a daily budget is likely to buy, before the salon commits to it.
     *
     * <p>This replaces "is there a slot left". With budgets nobody is refused, so the
     * honest thing to show is not availability but expectation: at this rate, against what
     * the other salons here are spending today, roughly this many people see you a day.
     *
     * <p>The estimate is measured, not invented. It is yesterday's impressions in this
     * country divided by yesterday's total daily budget — what one unit of currency
     * actually bought — multiplied by the rate being quoted. With no history there is no
     * honest number, and {@code forecastKnown} is false rather than a made-up one: a
     * salon that is quoted a figure and gets a fifth of it does not buy a second period.
     */
    public Map<String, Object> quote(long businessId, BigDecimal dailyBudget, int days) {
        Map<String, Object> settings = settings();
        settings.put("enabled", enabledFor(businessId));
        String country = countryOf(businessId);
        BigDecimal minDaily = (BigDecimal) settings.get("minDaily");
        BigDecimal rate = dailyBudget == null || dailyBudget.signum() <= 0 ? minDaily : dailyBudget;
        int safeDays = days <= 0 ? 7 : Math.min(days, (int) settings.get("maxDays"));

        Map<String, Object> out = new LinkedHashMap<>(settings);
        out.put("countryCode", country);
        out.put("currency", currencyOf(country));
        out.put("dailyBudget", rate);
        out.put("days", safeDays);
        out.put("total", rate.multiply(BigDecimal.valueOf(safeDays)));
        out.put("endsOn", LocalDateTime.now().plusDays(safeDays).toLocalDate().toString());
        out.put("alreadyRunning", currentFor(businessId) != null);

        Map<String, Object> forecast = forecast(country, rate);
        out.putAll(forecast);
        out.put("packages", packagesFor(businessId, country));
        return out;
    }

    /** The fixed-price packages the back office sells in this country, each with its own forecast. */
    public List<Map<String, Object>> packagesFor(long businessId, String country) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (country == null) return out;
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT id, public_id, name_az, name_en, name_ru, days, price, currency FROM promotion_packages "
                + "WHERE country_code = ? AND active ORDER BY sort_order, days", country)) {
            // The salon's own price if admin set one for this package, else the country default.
            com.booksy.platform.pricing.SalonPriceOverrides.Price eff = overrides.effective(businessId,
                    com.booksy.platform.pricing.SalonPriceOverrides.Kind.PROMO_PACKAGE,
                    ((Number) r.get("id")).longValue(), (BigDecimal) r.get("price"), (String) r.get("currency"));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(r.get("public_id")));
            m.put("nameAz", r.get("name_az"));
            m.put("nameEn", r.get("name_en"));
            m.put("nameRu", r.get("name_ru"));
            m.put("days", r.get("days"));
            m.put("price", eff.amount());
            m.put("currency", eff.currency());
            m.put("overridden", eff.overridden());
            m.put("defaultPrice", eff.defaultAmount());
            m.put("defaultCurrency", eff.defaultCurrency());
            m.putAll(forecast(country, dailyRate(eff.amount(), ((Number) r.get("days")).intValue())));
            out.add(m);
        }
        return out;
    }

    private static BigDecimal dailyRate(BigDecimal price, int days) {
        return price.divide(BigDecimal.valueOf(Math.max(1, days)), 2, java.math.RoundingMode.HALF_UP)
                .max(new BigDecimal("0.01"));
    }

    /**
     * Impressions a day, at this rate, judged by what money bought here yesterday.
     *
     * <p>Yesterday rather than today: today is half-served and would under-quote every
     * morning. Never throws — a missing forecast is a softer failure than a missing page.
     */
    private Map<String, Object> forecast(String country, BigDecimal dailyBudget) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("forecastKnown", false);
        out.put("forecastPerDay", 0L);
        if (country == null) return out;
        try {
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT COALESCE(SUM(s.impressions), 0) AS impressions, "
                    + "COALESCE(SUM(DISTINCT p.daily_budget), 0) AS budget "
                    + "FROM salon_promotions p "
                    + "JOIN promotion_stats s ON s.promotion_id = p.id "
                    + "WHERE p.country_code = ? AND s.on_date = CURRENT_DATE - 1", country);
            BigDecimal impressions = new BigDecimal(String.valueOf(row.get("impressions")));
            BigDecimal budget = new BigDecimal(String.valueOf(row.get("budget")));
            if (impressions.signum() <= 0 || budget.signum() <= 0) return out;

            // Impressions per unit of currency, then per this salon's rate.
            BigDecimal perUnit = impressions.divide(budget, 4, java.math.RoundingMode.HALF_UP);
            out.put("forecastKnown", true);
            out.put("forecastPerDay", perUnit.multiply(dailyBudget).setScale(0, java.math.RoundingMode.HALF_UP)
                    .longValueExact());
        } catch (Exception e) {
            log.debug("No forecast for {}: {}", country, e.getMessage());
        }
        return out;
    }

    /**
     * Reserve a fixed package (duration + price, set per country by the back office).
     *
     * <p>Created PENDING: placement starts when the money is confirmed, so a declined card
     * cannot buy placement. The caller sends the salon to Checkout and the webhook calls
     * {@link #activate}. The price is copied onto the row, so a later price edit never re-prices it.
     */
    @Transactional
    public Map<String, Object> buyPackage(long businessId, java.util.UUID packageId, String actor) {
        if (!enabledFor(businessId)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Promoted placement is not on sale right now");
        }
        Map<String, Object> current = currentFor(businessId);
        if (current != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "PENDING".equals(String.valueOf(current.get("status")))
                            ? "You have a campaign waiting to be paid for. Finish or cancel it first."
                            : "This salon is already advertising. Pause it, or wait for the run to end.");
        }
        String country = countryOf(businessId);
        List<Map<String, Object>> pkgs = packageId == null || country == null ? List.of() : jdbc.queryForList(
                "SELECT id, days, price, currency FROM promotion_packages "
                + "WHERE public_id = ? AND active AND country_code = ?", packageId, country);
        if (pkgs.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That package is not available");
        }
        Map<String, Object> pkg = pkgs.get(0);
        int days = ((Number) pkg.get("days")).intValue();
        com.booksy.platform.pricing.SalonPriceOverrides.Price eff = overrides.effective(businessId,
                com.booksy.platform.pricing.SalonPriceOverrides.Kind.PROMO_PACKAGE,
                ((Number) pkg.get("id")).longValue(), (BigDecimal) pkg.get("price"), (String) pkg.get("currency"));
        BigDecimal price = eff.amount();
        LocalDateTime from = LocalDateTime.now();
        LocalDateTime to = from.plusDays(days);
        Long id = jdbc.queryForObject(
                "INSERT INTO salon_promotions (business_id, country_code, starts_at, ends_at, "
                + "daily_budget, days, amount, currency, status, created_by, package_id, source) "
                + "VALUES (?,?,?,?,?,?,?,?, 'PENDING', ?, ?, 'PAID') RETURNING id",
                Long.class, businessId, country, from, to, dailyRate(price, days), days, price,
                eff.currency(), actor, pkg.get("id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("days", days);
        out.put("amount", price);
        out.put("currency", eff.currency());
        out.put("startsAt", from);
        out.put("endsAt", to);
        out.put("status", "PENDING");
        return out;
    }

    /**
     * Turn a paid promotion on.
     *
     * <p>Also stamps {@code businesses.featured_until}, which is what every existing read
     * already looks at — the public list, the badge, the admin screens. Writing both is
     * what lets this be added without touching any of them.
     */
    @Transactional
    public void activate(long promotionId, String paymentIntentId) {
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap(
                    "SELECT business_id, days, package_id, status FROM salon_promotions WHERE id = ?", promotionId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Promotion not found");
        }
        // Idempotent: only a reservation waiting for its money can be started, so a redelivered
        // webhook never extends the run a second time.
        // The window starts now, not when the salon clicked buy: the days are paid for from the payment.
        int started = jdbc.update("UPDATE salon_promotions SET status = 'ACTIVE', starts_at = now(), "
                + "ends_at = now() + make_interval(days => days), "
                + "stripe_payment_intent = COALESCE(?, stripe_payment_intent) WHERE id = ? AND status = 'PENDING'",
                paymentIntentId, promotionId);
        if (started == 0) return;
        long businessId = ((Number) row.get("business_id")).longValue();
        refreshFeaturedUntil(businessId);
        syncPromotedFlag(businessId);
        log.info("Promotion {} activated for business {}", promotionId, businessId);
    }

    /**
     * Placement bought through an admin custom charge (an agreed amount and number of days, no
     * package). Recorded as a PAID promotion for what was actually paid, and started now.
     * Idempotency is the caller's: it calls this only for the call that flipped the charge to PAID.
     */
    @Transactional
    public void startPaidCustom(long businessId, int days, BigDecimal amount, String currency, String paymentRef) {
        String country = countryOf(businessId);
        LocalDateTime from = LocalDateTime.now();
        Long id = jdbc.queryForObject(
                "INSERT INTO salon_promotions (business_id, country_code, starts_at, ends_at, "
                + "daily_budget, days, amount, currency, status, created_by, source) "
                + "VALUES (?,?,?,?,?,?,?,?, 'PENDING', 'custom-charge', 'PAID') RETURNING id",
                Long.class, businessId, country, from, from.plusDays(days), dailyRate(amount, days), days, amount, currency);
        activate(id, paymentRef);
    }

    /**
     * Admin grants free placement. Recorded as {@code FREE_GRANT} with who and why, so it is never
     * mistaken for something the salon paid for.
     */
    @Transactional
    public Map<String, Object> grantFree(long businessId, int days, String actor, String note) {
        if (days < 1 || days > 365) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be 1..365");
        }
        String country = countryOf(businessId);
        Long id = jdbc.queryForObject(
                "INSERT INTO salon_promotions (business_id, country_code, starts_at, ends_at, daily_budget, days, "
                + "amount, currency, status, created_by, source, granted_by, grant_note) "
                + "VALUES (?,?, now(), now() + make_interval(days => ?), 1, ?, 0, ?, 'ACTIVE', ?, 'FREE_GRANT', ?, ?) RETURNING id",
                Long.class, businessId, country, days, days, currencyOf(country), actor, actor,
                note == null ? null : note.substring(0, Math.min(255, note.length())));
        refreshFeaturedUntil(businessId);
        syncPromotedFlag(businessId);
        log.info("Free promotion {} granted to business {} by {}", id, businessId, actor);
        return Map.of("id", id, "days", days, "source", "FREE_GRANT");
    }

    /** Admin removes free placement. Paid promotion is untouched. */
    @Transactional
    public int revokeFree(long businessId) {
        int rows = jdbc.update("UPDATE salon_promotions SET status = 'CANCELLED' WHERE business_id = ? "
                + "AND source = 'FREE_GRANT' AND status IN ('ACTIVE', 'PAUSED')", businessId);
        refreshFeaturedUntil(businessId);
        syncPromotedFlag(businessId);
        return rows;
    }

    /** {@code featured_until} follows the latest end among running promotions (null when none runs). */
    private void refreshFeaturedUntil(long businessId) {
        jdbc.update("UPDATE businesses SET featured_until = (SELECT MAX(ends_at) FROM salon_promotions "
                + "WHERE business_id = ? AND status = 'ACTIVE' AND ends_at > now()) WHERE id = ?", businessId, businessId);
    }

    /**
     * {@code businesses.is_promoted} is derived, never set by hand: true exactly while the salon has
     * an ACTIVE promotion (paid or admin-granted) whose window is running.
     */
    public void syncPromotedFlag(long businessId) {
        jdbc.update("UPDATE businesses SET is_promoted = EXISTS (SELECT 1 FROM salon_promotions p "
                + "WHERE p.business_id = businesses.id AND p.status = 'ACTIVE' "
                + "AND p.starts_at <= now() AND p.ends_at > now()) WHERE id = ?", businessId);
    }

    /** Re-derives the flag for every salon whose stored value is wrong (used after expiry). */
    @Transactional
    public int syncAllPromotedFlags() {
        return jdbc.update("UPDATE businesses b SET is_promoted = NOT b.is_promoted WHERE b.is_promoted <> EXISTS ("
                + "SELECT 1 FROM salon_promotions p WHERE p.business_id = b.id AND p.status = 'ACTIVE' "
                + "AND p.starts_at <= now() AND p.ends_at > now())");
    }

    /**
     * A Stripe Checkout page for a reserved promotion.
     *
     * <p>Checkout rather than an off-session charge: this is the salon paying the platform,
     * and the salon's own card is not on file here — {@code customer_payment_methods} is the
     * customer app's, keyed to the person who books. The subscription flow already bills
     * salons this way, so this is the same road with a one-off amount instead of a price id.
     *
     * <p>The promotion id travels in the session metadata, which is what lets the webhook
     * turn the placement on without the salon having to come back to the app for it to
     * happen.
     */
    public String checkoutUrl(long businessId, long promotionId, String email,
                              String successUrl, String cancelUrl) {
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap(
                    "SELECT amount, currency, days FROM salon_promotions "
                    + "WHERE id = ? AND business_id = ? AND status = 'PENDING' AND source = 'PAID'",
                    promotionId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No promotion waiting to be paid for");
        }
        if (!billing.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payments are not configured");
        }
        BigDecimal amount = (BigDecimal) row.get("amount");
        String currency = row.get("currency") == null ? "PLN" : String.valueOf(row.get("currency")).toUpperCase();
        try {
            com.booksy.platform.payments.billing.BillingProvider.CheckoutLink link = billing.createOneOffCheckout(
                    new com.booksy.platform.payments.billing.BillingProvider.OneOffCheckout(
                            billingCustomers.ensureCustomer(businessId), email,
                            "booqi promoted placement, " + row.get("days") + " days", amount, currency,
                            com.booksy.platform.web.RedirectUrlValidator.withParam(
                                    redirectUrls.sanitizeForHub(successUrl), "session_id={CHECKOUT_SESSION_ID}"),
                            redirectUrls.sanitizeForHub(cancelUrl),
                            // "paymentType" separates this from a booking deposit, which arrives
                            // through the same endpoint.
                            Map.of("paymentType", "promotion", "promotionId", String.valueOf(promotionId),
                                    "businessId", String.valueOf(businessId))));
            log.info("Promotion {} checkout session {} created for business {}",
                    promotionId, link.sessionId(), businessId);
            return link.url();
        } catch (com.booksy.platform.payments.billing.BillingProviderException e) {
            log.error("Could not create promotion checkout for {}: {}", promotionId, e.getMessage());
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Payment provider error");
        }
    }

    // ----- who to show -----

    /**
     * The promoted salons to show on one surface, already limited and shuffled.
     *
     * @param countryCode where the viewer is; null shows nothing, because an advert for a
     *                    salon in another country is worse than no advert
     * @param exclude     ids already on screen, so a promoted salon is not shown twice
     * @return business ids, at most {@code promotions.max_per_list} of them
     */
    public List<Long> pick(String countryCode, List<Long> exclude, int limit) {
        if (countryCode == null || countryCode.isBlank() || limit <= 0) return List.of();
        try {
            // Least-served first.
            //
            // Shuffling would be fair on average and unfair in practice: over a morning's
            // traffic one salon can win the coin toss repeatedly, take the top place every
            // time, and the others pay the same price for less. Ordering by what has
            // actually been delivered today is a queue — whoever has had the fewest
            // impressions goes first, which pulls the group towards equal delivery instead
            // of hoping it averages out.
            //
            // random() breaks the ties, which is most of them at the start of a day when
            // every count is zero.
            List<Long> candidates = jdbc.queryForList(
                    "SELECT p.business_id FROM salon_promotions p "
                    + "LEFT JOIN promotion_stats s ON s.promotion_id = p.id AND s.on_date = CURRENT_DATE "
                    + "WHERE p.status = 'ACTIVE' AND p.country_code = ? "
                    + "AND p.starts_at <= now() AND p.ends_at > now() "
                    // A suspended salon stops being advertised the moment it is suspended.
                    + "AND EXISTS (SELECT 1 FROM businesses b WHERE b.id = p.business_id "
                    + "            AND b.suspended_at IS NULL AND NOT b.is_test "
                    + "            AND COALESCE(b.online_booking_enabled, true) = true) "
                    + "GROUP BY p.id, p.business_id, p.daily_budget "
                    // Impressions served today per unit of daily budget, lowest first. A
                    // salon on twice the rate is owed twice the impressions, so it reaches
                    // the same ratio half as often and is picked twice as much. Ordering by
                    // raw impressions would serve everyone equally and make paying more
                    // buy nothing.
                    + "ORDER BY COALESCE(SUM(s.impressions), 0) / p.daily_budget ASC, random()",
                    Long.class, countryCode.toUpperCase());

            List<Long> pool = new ArrayList<>(candidates);
            if (exclude != null) pool.removeAll(exclude);
            if (pool.isEmpty()) return List.of();
            return pool.subList(0, Math.min(limit, pool.size()));
        } catch (Exception e) {
            // An advert is never worth failing a salon list for.
            log.warn("Could not pick promotions for {}: {}", countryCode, e.getMessage());
            return List.of();
        }
    }

    /**
     * Order a known set of promoted salons, fairest first.
     *
     * <p>The caller has already worked out which promoted salons belong in this list —
     * by area, by search term — so this only decides the order among them and how many
     * survive the cap. Same rule as {@link #pick}: whoever has been shown least today goes
     * first.
     */
    public List<Long> rank(List<Long> promotedBusinessIds, int limit) {
        int cap = Math.min(limit <= 0 ? maxPerList() : limit, maxPerList());
        if (cap <= 0 || promotedBusinessIds.isEmpty()) return List.of();
        List<Long> ordered = jdbc.queryForList(
                "SELECT p.business_id FROM salon_promotions p "
                + "LEFT JOIN promotion_stats s ON s.promotion_id = p.id AND s.on_date = CURRENT_DATE "
                + "WHERE p.status = 'ACTIVE' AND p.starts_at <= now() AND p.ends_at > now() "
                + "AND p.business_id = ANY (?) "
                + "GROUP BY p.id, p.business_id, p.daily_budget "
                // See pick(): share owed is proportional to the rate paid.
                + "ORDER BY COALESCE(SUM(s.impressions), 0) / p.daily_budget ASC, random()",
                Long.class,
                (Object) promotedBusinessIds.toArray(new Long[0]));
        // A salon that is featured without a promotion row behind it — an administrator
        // granted it by hand, which V72 has always allowed — has no impressions to rank by.
        // It goes after the paying ones rather than being dropped.
        List<Long> out = new ArrayList<>(ordered);
        for (Long id : promotedBusinessIds) {
            if (!out.contains(id)) out.add(id);
        }
        return out.subList(0, Math.min(cap, out.size()));
    }

    /** How many promoted salons one list may carry. */
    public int maxPerList() {
        return (int) settings().get("maxPerList");
    }

    // ----- what it delivered -----

    /**
     * Count impressions or clicks against whatever promotion is running for these salons.
     *
     * <p>Upserted into a daily row per surface. Never throws and never blocks: a counter
     * that can fail a salon search is a worse bug than a lost impression.
     */
    public void record(List<Long> businessIds, String surface, boolean click) {
        if (businessIds == null || businessIds.isEmpty()) return;
        String safeSurface = SURFACES.contains(surface) ? surface : "list";
        String column = click ? "clicks" : "impressions";
        try {
            for (Long businessId : businessIds) {
                jdbc.update(
                        "INSERT INTO promotion_stats (promotion_id, on_date, surface, " + column + ") "
                        + "SELECT p.id, CURRENT_DATE, ?, 1 FROM salon_promotions p "
                        + "WHERE p.business_id = ? AND p.status = 'ACTIVE' "
                        + "AND p.starts_at <= now() AND p.ends_at > now() "
                        + "ON CONFLICT (promotion_id, on_date, surface) "
                        + "DO UPDATE SET " + column + " = promotion_stats." + column + " + 1",
                        safeSurface, businessId);
            }
        } catch (Exception e) {
            log.debug("Could not record promotion {}: {}", column, e.getMessage());
        }
    }

    /**
     * Drop a reservation that was never paid for.
     *
     * <p>The salon's own way out of a checkout it abandoned, or one whose payment never
     * confirmed. Only PENDING: a campaign that has been paid for is not cancelled by a
     * button, it is paused.
     */
    @Transactional
    public void discard(long businessId, long promotionId) {
        int rows = jdbc.update(
                "UPDATE salon_promotions SET status = 'CANCELLED' "
                + "WHERE id = ? AND business_id = ? AND status = 'PENDING'", promotionId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "That reservation is not waiting to be paid for");
        }
        log.info("Promotion {} reservation discarded by business {}", promotionId, businessId);
    }

    /**
     * Stop delivering, without ending the campaign.
     *
     * <p>The salon paid for a number of days of delivery, so the days it is paused are
     * given back rather than burnt: {@code ends_at} is pushed out by however long it stayed
     * paused when it resumes. Anything else charges for a week in which nothing was shown.
     *
     * <p>{@code featured_until} is cleared at the same time, because that is the column
     * every list actually reads — leaving it would pause the ledger and nothing else.
     */
    @Transactional
    public Map<String, Object> pause(long businessId, long promotionId) {
        int rows = jdbc.update(
                "UPDATE salon_promotions SET status = 'PAUSED', paused_at = now() "
                + "WHERE id = ? AND business_id = ? AND status = 'ACTIVE'", promotionId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That campaign is not running");
        }
        refreshFeaturedUntil(businessId);
        syncPromotedFlag(businessId);
        log.info("Promotion {} paused by business {}", promotionId, businessId);
        return currentFor(businessId) == null ? Map.of("status", "PAUSED") : currentFor(businessId);
    }

    /** Start delivering again, with the paused days added back to the end. */
    @Transactional
    public Map<String, Object> resume(long businessId, long promotionId) {
        int rows = jdbc.update(
                "UPDATE salon_promotions SET status = 'ACTIVE', "
                // The days it stood still are added to the end, so the campaign delivers
                // the number of days that were paid for rather than the number that elapsed.
                + "ends_at = ends_at + (now() - COALESCE(paused_at, now())), "
                + "paused_at = NULL "
                + "WHERE id = ? AND business_id = ? AND status = 'PAUSED'", promotionId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That campaign is not paused");
        }
        refreshFeaturedUntil(businessId);
        syncPromotedFlag(businessId);
        log.info("Promotion {} resumed by business {}", promotionId, businessId);
        return currentFor(businessId);
    }

    /** What a salon bought and what it returned, newest first. */
    public List<Map<String, Object>> history(long businessId) {
        return jdbc.queryForList(
                "SELECT p.id, p.starts_at AS \"startsAt\", p.ends_at AS \"endsAt\", p.amount, "
                + "p.daily_budget AS \"dailyBudget\", p.days, "
                + "p.currency, p.status, p.country_code AS \"countryCode\", p.source, "
                + "COALESCE(SUM(s.impressions), 0) AS impressions, "
                + "COALESCE(SUM(s.clicks), 0) AS clicks "
                + "FROM salon_promotions p LEFT JOIN promotion_stats s ON s.promotion_id = p.id "
                + "WHERE p.business_id = ? "
                + "GROUP BY p.id ORDER BY p.created_at DESC LIMIT 50", businessId);
    }

    /** The daily chart behind one promotion. */
    public List<Map<String, Object>> daily(long businessId, long promotionId) {
        return jdbc.queryForList(
                "SELECT s.on_date AS \"onDate\", s.surface, s.impressions, s.clicks "
                + "FROM promotion_stats s JOIN salon_promotions p ON p.id = s.promotion_id "
                + "WHERE s.promotion_id = ? AND p.business_id = ? "
                + "ORDER BY s.on_date", promotionId, businessId);
    }

    /**
     * Close promotions whose period is over.
     *
     * <p>{@code featured_until} expires on its own — every read compares it to now — so this
     * is only about the ledger telling the truth about what is still running.
     */
    @Transactional
    public int expire() {
        int rows = jdbc.update(
                "UPDATE salon_promotions SET status = 'ENDED' "
                // A paused campaign expires too: its window still runs out, it is simply
                // not delivering while it waits.
                + "WHERE status IN ('ACTIVE', 'PAUSED') AND ends_at <= now()");
        if (rows > 0) log.info("Promotions ended: {}", rows);
        // Window ends flip the derived flag too, even when nothing was left to mark ENDED.
        syncAllPromotedFlags();
        return rows;
    }

    // ------------------------------------------------------------------

    /** Whatever is running for this salon right now, or null. */
    public Map<String, Object> currentFor(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, starts_at AS \"startsAt\", ends_at AS \"endsAt\", status "
                + "FROM salon_promotions WHERE business_id = ? AND status IN ('PENDING', 'ACTIVE', 'PAUSED') "
                + "AND ends_at > now() ORDER BY ends_at DESC LIMIT 1", businessId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String countryOf(long businessId) {
        try {
            return jdbc.queryForObject(
                    "SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
        } catch (Exception e) {
            return null;
        }
    }

    private String currencyOf(String country) {
        if (country == null) return null;
        try {
            return jdbc.queryForObject(
                    "SELECT currency FROM supported_countries WHERE code = ?", String.class, country);
        } catch (Exception e) {
            return null;
        }
    }

    private static BigDecimal decimal(String raw, BigDecimal fallback) {
        try {
            return raw == null || raw.isBlank() ? fallback : new BigDecimal(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int integer(String raw, int fallback) {
        try {
            return raw == null || raw.isBlank() ? fallback : Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}

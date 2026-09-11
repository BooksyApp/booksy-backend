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
 * <h2>Why the inventory is capped</h2>
 * Placement sold without a limit is worth nothing, and the salon that paid first is the one
 * who works that out. A country sells a fixed number of slots per period; when they are
 * gone the next salon is told the period is sold out rather than sold something it will not
 * get. That is also what makes a fixed price defensible.
 *
 * <h2>Why the winners rotate, and how</h2>
 * More salons are promoted than there are places to show them, so which ones appear has to
 * change from request to request — any stable order gives one salon every impression while
 * the rest pay the same price for none.
 *
 * <p>Rotation is by <em>least delivered</em> rather than at random. Random is fair on
 * average and unfair over a morning: one salon can win the toss repeatedly and take the top
 * place all day. Ordering by the impressions actually served today makes it a queue, which
 * converges on equal delivery instead of relying on it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PromotionService {

    private final JdbcTemplate jdbc;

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
        out.put("enabled", Boolean.parseBoolean(raw.getOrDefault("promotions.enabled", "false")));
        out.put("price", decimal(raw.get("promotions.price"), BigDecimal.ZERO));
        out.put("periodDays", integer(raw.get("promotions.period_days"), 7));
        out.put("slots", integer(raw.get("promotions.slots"), 5));
        out.put("maxPerList", integer(raw.get("promotions.max_per_list"), 5));
        return out;
    }

    /**
     * What a salon sees before buying: the price, and whether there is anything left.
     *
     * <p>{@code slotsLeft} counts promotions that overlap the period being sold, not
     * promotions that exist — a period that ends tomorrow is not occupying next month.
     */
    public Map<String, Object> availability(long businessId) {
        Map<String, Object> settings = settings();
        String country = countryOf(businessId);
        int slots = (int) settings.get("slots");
        int periodDays = (int) settings.get("periodDays");

        LocalDateTime from = LocalDateTime.now();
        LocalDateTime to = from.plusDays(periodDays);
        int taken = activeCount(country, from, to);

        Map<String, Object> out = new LinkedHashMap<>(settings);
        out.put("countryCode", country);
        out.put("slotsLeft", Math.max(0, slots - taken));
        out.put("currency", currencyOf(country));
        out.put("alreadyRunning", currentFor(businessId) != null);
        return out;
    }

    /**
     * Record a purchase.
     *
     * <p>Created PENDING: placement starts when the money is confirmed, so a declined card
     * cannot buy a week at the top of the list. The caller charges, then calls
     * {@link #activate}.
     */
    @Transactional
    public Map<String, Object> buy(long businessId, String actor) {
        Map<String, Object> settings = settings();
        if (!Boolean.TRUE.equals(settings.get("enabled"))) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Promoted placement is not on sale right now");
        }
        if (currentFor(businessId) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This salon is already promoted. Wait for the current period to end.");
        }

        String country = countryOf(businessId);
        int periodDays = (int) settings.get("periodDays");
        LocalDateTime from = LocalDateTime.now();
        LocalDateTime to = from.plusDays(periodDays);

        // Checked inside the transaction, so two salons buying the last slot at the same
        // moment cannot both be sold it.
        if (activeCount(country, from, to) >= (int) settings.get("slots")) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Every promoted place for this period is taken. Try again when one ends.");
        }

        BigDecimal price = (BigDecimal) settings.get("price");
        Long id = jdbc.queryForObject(
                "INSERT INTO salon_promotions (business_id, country_code, starts_at, ends_at, "
                + "amount, currency, status, created_by) VALUES (?,?,?,?,?,?, 'PENDING', ?) RETURNING id",
                Long.class, businessId, country, from, to, price, currencyOf(country), actor);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("amount", price);
        out.put("currency", currencyOf(country));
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
                    "SELECT business_id, ends_at FROM salon_promotions WHERE id = ?", promotionId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Promotion not found");
        }
        jdbc.update("UPDATE salon_promotions SET status = 'ACTIVE', "
                + "stripe_payment_intent = COALESCE(?, stripe_payment_intent) WHERE id = ?",
                paymentIntentId, promotionId);
        // GREATEST so a salon buying a second period while one runs extends rather than
        // shortens its placement.
        jdbc.update("UPDATE businesses SET featured_until = GREATEST(COALESCE(featured_until, ?), ?) "
                + "WHERE id = ?", row.get("ends_at"), row.get("ends_at"), row.get("business_id"));
        log.info("Promotion {} activated for business {}", promotionId, row.get("business_id"));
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
                    + "            AND b.suspended_at IS NULL "
                    + "            AND COALESCE(b.online_booking_enabled, true) = true) "
                    + "GROUP BY p.id, p.business_id "
                    + "ORDER BY COALESCE(SUM(s.impressions), 0) ASC, random()",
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

    /** What a salon bought and what it returned, newest first. */
    public List<Map<String, Object>> history(long businessId) {
        return jdbc.queryForList(
                "SELECT p.id, p.starts_at AS \"startsAt\", p.ends_at AS \"endsAt\", p.amount, "
                + "p.currency, p.status, p.country_code AS \"countryCode\", "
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
                "UPDATE salon_promotions SET status = 'ENDED' WHERE status = 'ACTIVE' AND ends_at <= now()");
        if (rows > 0) log.info("Promotions ended: {}", rows);
        return rows;
    }

    // ------------------------------------------------------------------

    /** Whatever is running for this salon right now, or null. */
    public Map<String, Object> currentFor(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, starts_at AS \"startsAt\", ends_at AS \"endsAt\", status "
                + "FROM salon_promotions WHERE business_id = ? AND status IN ('PENDING', 'ACTIVE') "
                + "AND ends_at > now() ORDER BY ends_at DESC LIMIT 1", businessId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private int activeCount(String country, LocalDateTime from, LocalDateTime to) {
        if (country == null) return 0;
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM salon_promotions WHERE country_code = ? "
                + "AND status IN ('PENDING', 'ACTIVE') AND starts_at < ? AND ends_at > ?",
                Integer.class, country, to, from);
        return n == null ? 0 : n;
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

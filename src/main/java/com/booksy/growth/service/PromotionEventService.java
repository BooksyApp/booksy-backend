package com.booksy.growth.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.booksy.growth.service.PromotionTokens.Claims;

/**
 * Counting what advertisers pay for (ADS-01). Nothing is counted when a list is served: the web
 * reports a <em>viewable</em> impression (50% of the card, one continuous second, tab visible) or a click,
 * each carrying the token the server signed when it served the slot.
 *
 * <p>Every event is validated, then either counted (VALID) or kept as filtered with a reason, so the
 * salon can see how much was thrown away. Dedupe is in the database (advisory lock + unique index), not
 * in memory; daily totals are one atomic upsert in the same transaction as the raw row.
 */
@Slf4j
@Service
public class PromotionEventService {

    public static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    static final Duration TOKEN_MAX_AGE = Duration.ofMinutes(30);
    static final Duration DEDUPE_WINDOW = Duration.ofMinutes(30);
    static final Duration ATTRIBUTION_WINDOW = Duration.ofDays(7);
    static final int MAX_EVENTS_PER_MINUTE = 60;
    static final int MAX_BATCH = 50;
    static final int MIN_VIEW_MS = 1000;

    /** One event as the client sent it. {@code type} is "impression" or "click". */
    public record EventIn(String type, String token, Integer visibleMs) {}

    /** Who sent it. {@code userEmail}/{@code role} come from the verified sign-in, never from the body. */
    public record Ctx(String ip, String userAgent, boolean prefetch, boolean webdriver, String anonId,
                      String userEmail, String role) {}

    /** What happened to a batch, for the caller's response and for tests. */
    public record Outcome(int counted, int filtered, int duplicates, int rejected, boolean rateLimited) {}

    private final JdbcTemplate jdbc;
    private final PromotionTokens tokens;
    private final TransactionTemplate tx;
    private final Cache<String, AtomicInteger> perMinute = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1)).maximumSize(100_000).build();

    public PromotionEventService(JdbcTemplate jdbc, PromotionTokens tokens, PlatformTransactionManager txm) {
        this.jdbc = jdbc;
        this.tokens = tokens;
        this.tx = new TransactionTemplate(txm);
    }

    public Outcome ingest(List<EventIn> events, Ctx ctx) {
        return ingest(events, ctx, Instant.now());
    }

    public Outcome ingest(List<EventIn> events, Ctx ctx, Instant now) {
        if (events == null || events.isEmpty()) return new Outcome(0, 0, 0, 0, false);
        List<EventIn> batch = events.size() > MAX_BATCH ? events.subList(0, MAX_BATCH) : events;

        String ipHash = tokens.hash("ip", ctx.ip() == null ? "unknown" : ctx.ip());
        int seen = perMinute.get(ipHash, k -> new AtomicInteger()).addAndGet(batch.size());
        if (seen > MAX_EVENTS_PER_MINUTE) {
            log.warn("promotion events dropped: rate limit ({} events/min from one hashed IP {})", seen, ipHash.substring(0, 8));
            return new Outcome(0, 0, 0, batch.size(), true);
        }

        String machine = TrafficFilter.machineReason(ctx.userAgent(), ctx.webdriver(), ctx.prefetch());
        Long userId = ctx.userEmail() == null ? null : userIdOf(ctx.userEmail());
        String userKey = userId == null ? null : tokens.hash("user", String.valueOf(userId));
        String anonKey = ctx.anonId() == null || ctx.anonId().isBlank() || ctx.anonId().length() > 80
                ? null : tokens.hash("anon", ctx.anonId());
        // No id at all (storage blocked): the best stable thing is network + browser, hashed.
        String viewerKey = userKey != null ? userKey : anonKey != null ? anonKey
                : tokens.hash("fp", ipHash + "|" + (ctx.userAgent() == null ? "" : ctx.userAgent()));

        int counted = 0, filtered = 0, dupes = 0, rejected = 0;
        for (EventIn e : batch) {
            Claims c = e == null ? null : tokens.verify(e.token()).orElse(null);
            boolean click = e != null && "click".equalsIgnoreCase(e.type());
            boolean impression = e != null && "impression".equalsIgnoreCase(e.type());
            if (c == null || !(click || impression)) {
                rejected++;
                log.info("promotion event rejected: bad signature or type");
                continue;
            }
            String result = tx.execute(s -> process(c, click, e.visibleMs(), machine, ctx, userId, userKey, anonKey,
                    viewerKey, ipHash, now));
            switch (result == null ? "rejected" : result) {
                case "counted" -> counted++;
                case "duplicate" -> dupes++;
                case "rejected" -> rejected++;
                default -> filtered++;
            }
        }
        return new Outcome(counted, filtered, dupes, rejected, false);
    }

    /** @return "counted", "duplicate", "rejected" (promotion unknown) or the filter reason. */
    private String process(Claims c, boolean click, Integer visibleMs, String machine, Ctx ctx, Long userId,
                           String userKey, String anonKey, String viewerKey, String ipHash, Instant now) {
        List<Map<String, Object>> promo = jdbc.queryForList(
                "SELECT business_id, status, starts_at, ends_at FROM salon_promotions WHERE id = ?", c.promotionId());
        if (promo.isEmpty()) return "rejected";
        long businessId = ((Number) promo.get(0).get("business_id")).longValue();

        String reason = filterReason(c, click, visibleMs, machine, ctx, userId, userKey, anonKey, businessId,
                promo.get(0), now);
        LocalDate day = now.atZone(BAKU).toLocalDate();
        long bucket = now.getEpochSecond() / DEDUPE_WINDOW.toSeconds();
        String kind = click ? "CLICK" : "IMPRESSION";

        if (reason != null) {
            insertEvent(c, businessId, kind, viewerKey, anonKey, ipHash, now, day, bucket, false, reason, false, visibleMs);
            bump(c, day, click ? "filtered_clicks" : "filtered_impressions", 1);
            return reason;
        }

        // One viewer, one promotion: serialised so two tabs cannot both pass the check below.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                c.promotionId() + ":" + (anonKey != null ? anonKey : viewerKey));

        String[] keys = userKey != null && anonKey != null ? new String[] {userKey, anonKey}
                : new String[] {viewerKey};
        Timestamp since = Timestamp.from(now.minus(DEDUPE_WINDOW));
        boolean duplicate = Boolean.TRUE.equals(jdbc.query(
                "SELECT EXISTS (SELECT 1 FROM promotion_events WHERE promotion_id = ? AND kind = ? AND valid "
                + "AND (viewer_key = ANY(?) OR anon_key = ANY(?)) AND (kind = 'CLICK' OR placement = ?) "
                + "AND created_at > ?)",
                ps -> {
                    ps.setLong(1, c.promotionId());
                    ps.setString(2, kind);
                    ps.setArray(3, ps.getConnection().createArrayOf("text", keys));
                    ps.setArray(4, ps.getConnection().createArrayOf("text", keys));
                    ps.setString(5, c.placement());
                    ps.setTimestamp(6, since);
                }, rs -> rs.next() && rs.getBoolean(1)));
        if (duplicate) {
            insertEvent(c, businessId, kind, viewerKey, anonKey, ipHash, now, day, bucket, false, "duplicate", false, visibleMs);
            bump(c, day, click ? "duplicate_clicks" : "duplicate_impressions", 1);
            return "duplicate";
        }

        boolean flagged = false;
        boolean firstToday = false;
        if (click) {
            // A tap with no viewable impression behind it still counts, but is marked for review.
            flagged = !Boolean.TRUE.equals(jdbc.query(
                    "SELECT EXISTS (SELECT 1 FROM promotion_events WHERE promotion_id = ? AND kind = 'IMPRESSION' AND valid "
                    + "AND (viewer_key = ANY(?) OR anon_key = ANY(?)) AND created_at >= ?)",
                    ps -> {
                        ps.setLong(1, c.promotionId());
                        ps.setArray(2, ps.getConnection().createArrayOf("text", keys));
                        ps.setArray(3, ps.getConnection().createArrayOf("text", keys));
                        ps.setTimestamp(4, Timestamp.from(Instant.ofEpochSecond(c.servedAtEpochSec())));
                    }, rs -> rs.next() && rs.getBoolean(1)));
        } else {
            firstToday = !Boolean.TRUE.equals(jdbc.query(
                    "SELECT EXISTS (SELECT 1 FROM promotion_events WHERE promotion_id = ? AND kind = 'IMPRESSION' AND valid "
                    + "AND day = ? AND (viewer_key = ANY(?) OR anon_key = ANY(?)))",
                    ps -> {
                        ps.setLong(1, c.promotionId());
                        ps.setDate(2, java.sql.Date.valueOf(day));
                        ps.setArray(3, ps.getConnection().createArrayOf("text", keys));
                        ps.setArray(4, ps.getConnection().createArrayOf("text", keys));
                    }, rs -> rs.next() && rs.getBoolean(1)));
        }
        try {
            insertEvent(c, businessId, kind, viewerKey, anonKey, ipHash, now, day, bucket, true, null, flagged, visibleMs);
        } catch (org.springframework.dao.DuplicateKeyException race) {
            // The unique index is the last word when two instances raced past the check.
            return "duplicate";
        }
        bump(c, day, click ? "clicks" : "impressions", 1);
        if (flagged) bump(c, day, "flagged_clicks", 1);
        if (firstToday) bump(c, day, "unique_viewers", 1);
        return "counted";
    }

    private String filterReason(Claims c, boolean click, Integer visibleMs, String machine, Ctx ctx, Long userId,
                                String userKey, String anonKey, long businessId, Map<String, Object> promo, Instant now) {
        if (machine != null) return machine;
        if ("ADMIN".equalsIgnoreCase(ctx.role())) return "admin";
        if (userId != null && isOwnerOrStaff(userId, businessId)) return "own_account";
        Instant served = Instant.ofEpochSecond(c.servedAtEpochSec());
        if (served.isAfter(now.plusSeconds(120)) || Duration.between(served, now).compareTo(TOKEN_MAX_AGE) > 0) {
            return "expired";
        }
        String status = String.valueOf(promo.get("status"));
        Timestamp starts = (Timestamp) promo.get("starts_at");
        Timestamp ends = (Timestamp) promo.get("ends_at");
        boolean everRan = "ACTIVE".equals(status) || "PAUSED".equals(status) || "ENDED".equals(status);
        if (!everRan || starts.toInstant().isAfter(served) || !ends.toInstant().isAfter(served)) return "inactive";
        if (c.viewerKey() != null && !c.viewerKey().isEmpty()
                && !c.viewerKey().equals(anonKey) && !c.viewerKey().equals(userKey)) {
            return "viewer_mismatch";
        }
        if (!click && (visibleMs == null || visibleMs < MIN_VIEW_MS)) return "not_viewable";
        return null;
    }

    private void insertEvent(Claims c, long businessId, String kind, String viewerKey, String anonKey, String ipHash,
                             Instant now, LocalDate day, long bucket, boolean valid, String reason, boolean flagged,
                             Integer visibleMs) {
        jdbc.update("INSERT INTO promotion_events (promotion_id, business_id, kind, placement, position, viewer_key, "
                + "anon_key, ip_hash, served_at, created_at, day, window_bucket, valid, reason, flagged, visible_ms) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                c.promotionId(), businessId, kind, c.placement(), c.position(), viewerKey, anonKey, ipHash,
                Timestamp.from(Instant.ofEpochSecond(c.servedAtEpochSec())), Timestamp.from(now),
                java.sql.Date.valueOf(day), bucket, valid, reason, flagged, visibleMs);
    }

    /** One atomic upsert into the daily aggregate; the column name is one of ours, never client input. */
    private void bump(Claims c, LocalDate day, String column, long by) {
        jdbc.update("INSERT INTO promotion_stats (promotion_id, on_date, surface, " + column + ") VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (promotion_id, on_date, surface) DO UPDATE SET " + column
                + " = promotion_stats." + column + " + EXCLUDED." + column,
                c.promotionId(), java.sql.Date.valueOf(day), c.placement(), by);
    }

    private Long userIdOf(String email) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM users WHERE lower(email) = lower(?)", Long.class, email);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private boolean isOwnerOrStaff(long userId, long businessId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM businesses b WHERE b.id = ? AND b.owner_id = ?) "
                + "OR EXISTS (SELECT 1 FROM staff s WHERE s.business_id = ? AND s.user_id = ?)",
                Boolean.class, businessId, userId, businessId, userId));
    }

    // ----- serving (tokens) and attribution -----

    /**
     * Tokens for the promoted salons in one served list.
     *
     * @param positions business id to its 1-based place in the list
     * @return business id to token, only for those with a running promotion
     */
    public Map<Long, String> issueTokens(Map<Long, Integer> positions, String placement, String viewerHint, Instant now) {
        if (positions.isEmpty()) return Map.of();
        String place = PromotionTokens.PLACEMENTS.contains(placement) ? placement : "list";
        String viewer = viewerHint == null || viewerHint.isBlank() || viewerHint.length() > 80
                ? "" : tokens.hash("anon", viewerHint);
        List<Map<String, Object>> rows = jdbc.query(
                "SELECT DISTINCT ON (business_id) business_id, id FROM salon_promotions "
                + "WHERE business_id = ANY(?) AND status = 'ACTIVE' AND starts_at <= ? AND ends_at > ? "
                + "ORDER BY business_id, id DESC",
                ps -> {
                    ps.setArray(1, ps.getConnection().createArrayOf("bigint", positions.keySet().toArray()));
                    ps.setTimestamp(2, Timestamp.from(now));
                    ps.setTimestamp(3, Timestamp.from(now));
                }, (rs, i) -> Map.<String, Object>of("b", rs.getLong(1), "p", rs.getLong(2)));
        Map<Long, String> out = new java.util.LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            long b = (Long) r.get("b");
            out.put(b, tokens.sign(new Claims((Long) r.get("p"), place, positions.get(b), now.getEpochSecond(), viewer)));
        }
        return out;
    }

    /**
     * Last-click attribution: the booking belongs to the promotion this person clicked most recently in
     * the 7 days before it, for this salon. Idempotent per booking.
     *
     * @return the promotion id credited, or null
     */
    public Long attributeBooking(long businessId, long bookingId, String customerEmail, String anonId, Instant now) {
        List<String> keys = new ArrayList<>();
        Long userId = customerEmail == null ? null : userIdOf(customerEmail);
        if (userId != null) keys.add(tokens.hash("user", String.valueOf(userId)));
        if (anonId != null && !anonId.isBlank() && anonId.length() <= 80) keys.add(tokens.hash("anon", anonId));
        if (keys.isEmpty()) return null;
        List<Map<String, Object>> click = jdbc.query(
                "SELECT id, promotion_id, viewer_key FROM promotion_events WHERE business_id = ? AND kind = 'CLICK' "
                + "AND valid AND (viewer_key = ANY(?) OR anon_key = ANY(?)) AND created_at > ? AND created_at <= ? "
                + "ORDER BY created_at DESC LIMIT 1",
                ps -> {
                    ps.setLong(1, businessId);
                    ps.setArray(2, ps.getConnection().createArrayOf("text", keys.toArray()));
                    ps.setArray(3, ps.getConnection().createArrayOf("text", keys.toArray()));
                    ps.setTimestamp(4, Timestamp.from(now.minus(ATTRIBUTION_WINDOW)));
                    ps.setTimestamp(5, Timestamp.from(now));
                }, (rs, i) -> Map.<String, Object>of("id", rs.getLong(1), "p", rs.getLong(2), "v", rs.getString(3)));
        if (click.isEmpty()) return null;
        Map<String, Object> hit = click.get(0);
        jdbc.update("INSERT INTO promotion_attributions (booking_id, promotion_id, business_id, click_event_id, viewer_key, "
                + "created_at, day) VALUES (?,?,?,?,?,?,?) ON CONFLICT (booking_id) DO NOTHING",
                bookingId, hit.get("p"), businessId, hit.get("id"), hit.get("v"), Timestamp.from(now),
                java.sql.Date.valueOf(now.atZone(BAKU).toLocalDate()));
        return (Long) hit.get("p");
    }
}

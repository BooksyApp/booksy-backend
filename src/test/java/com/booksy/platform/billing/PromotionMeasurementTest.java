package com.booksy.platform.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.booksy.growth.service.PromotionEventService;
import com.booksy.growth.service.PromotionEventService.Ctx;
import com.booksy.growth.service.PromotionEventService.EventIn;
import com.booksy.growth.service.PromotionEventService.Outcome;
import com.booksy.growth.service.PromotionReportService;
import com.booksy.growth.service.PromotionTokens;
import com.booksy.growth.service.PromotionTokens.Claims;

/** ADS-01 against a real Postgres: validation, dedupe windows, exclusions, attribution, aggregation. */
class PromotionMeasurementTest extends BillingTestBase {

    static final String CHROME = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 Chrome/120.0 Safari/537.36";

    @Autowired PromotionEventService events;
    @Autowired PromotionTokens tokens;
    @Autowired PromotionReportService reports;

    private long promo(long biz, String status) {
        return jdbc.queryForObject("INSERT INTO salon_promotions (business_id, country_code, starts_at, ends_at, amount, "
                + "currency, status, daily_budget, days, source) VALUES (?, 'AZ', now() - interval '1 day', "
                + "now() + interval '9 days', 100, 'AZN', ?, 10, 10, 'PAID') RETURNING id", Long.class, biz, status);
    }

    private String token(long promoId, String placement, Instant servedAt, String viewer) {
        return tokens.sign(new Claims(promoId, placement, 1, servedAt.getEpochSecond(), viewer));
    }

    private Ctx human(String ip, String anon) {
        return new Ctx(ip, CHROME, false, false, anon, null, null);
    }

    private static EventIn imp(String token) { return new EventIn("impression", token, 1200); }
    private static EventIn click(String token) { return new EventIn("click", token, null); }

    private long count(String sql, Object... a) {
        return jdbc.queryForObject(sql, Long.class, a);
    }

    private Map<String, Object> row(long promoId) {
        return reports.list(null, promoId, null, 1).get(0);
    }

    @Test
    void aViewableImpressionCountsOnceAndAggregatesAtomically() {
        long promo = promo(salon("Ads One", "AZ", "AZN"), "ACTIVE");
        Instant now = Instant.now();
        String t = token(promo, "list", now, "");

        Outcome first = events.ingest(List.of(imp(t)), human("10.0.0.1", "anon-1"), now);
        Outcome again = events.ingest(List.of(imp(t)), human("10.0.0.1", "anon-1"), now.plusSeconds(60));

        assertThat(first.counted()).isEqualTo(1);
        assertThat(again.duplicates()).isEqualTo(1);
        Map<String, Object> r = row(promo);
        assertThat(((Number) r.get("impressions")).longValue()).isEqualTo(1);
        assertThat(((Number) r.get("duplicates")).longValue()).isEqualTo(1);
        assertThat(((Number) r.get("uniqueViewers")).longValue()).isEqualTo(1);
        assertThat(count("SELECT unique_viewers FROM promotion_stats WHERE promotion_id = ?", promo)).isEqualTo(1);
    }

    @Test
    void theDedupeWindowIsThirtyMinutesPerViewerAndPlacement() {
        long promo = promo(salon("Ads Two", "AZ", "AZN"), "ACTIVE");
        Instant t0 = Instant.now().minusSeconds(3600);
        String list = token(promo, "list", t0, "");
        String search = token(promo, "search", t0, "");
        Ctx me = human("10.0.0.2", "anon-2");

        assertThat(events.ingest(List.of(imp(list)), me, t0).counted()).isEqualTo(1);
        // another placement is its own slot
        assertThat(events.ingest(List.of(imp(search)), me, t0.plusSeconds(10)).counted()).isEqualTo(1);
        // 29 minutes later: still the same window (token still fresh at 29 min)
        assertThat(events.ingest(List.of(imp(list)), me, t0.plusSeconds(29 * 60)).duplicates()).isEqualTo(1);
        // 31 minutes after the first count: a new impression (fresh token)
        String fresh = token(promo, "list", t0.plusSeconds(31 * 60), "");
        assertThat(events.ingest(List.of(imp(fresh)), me, t0.plusSeconds(31 * 60)).counted()).isEqualTo(1);
        // another viewer is a different person
        assertThat(events.ingest(List.of(imp(token(promo, "list", t0.plusSeconds(31 * 60), ""))),
                human("10.0.0.3", "anon-3"), t0.plusSeconds(31 * 60)).counted()).isEqualTo(1);
        assertThat(count("SELECT impressions FROM promotion_stats WHERE promotion_id = ? AND surface = 'list'", promo))
                .isEqualTo(3);
    }

    @Test
    void forgedExpiredInactiveAndTooShortEventsAreNotCounted() {
        long biz = salon("Ads Three", "AZ", "AZN");
        long promo = promo(biz, "ACTIVE");
        long pending = promo(biz, "PENDING");
        Instant now = Instant.now();
        Ctx me = human("10.0.0.4", "anon-4");

        assertThat(events.ingest(List.of(imp("v1.forged.sig")), me, now).rejected()).isEqualTo(1);
        assertThat(events.ingest(List.of(imp(token(promo, "list", now.minusSeconds(31 * 60), ""))), me, now).filtered())
                .isEqualTo(1);
        assertThat(events.ingest(List.of(imp(token(pending, "list", now, ""))), me, now).filtered()).isEqualTo(1);
        assertThat(events.ingest(List.of(new EventIn("impression", token(promo, "list", now, ""), 400)), me, now)
                .filtered()).isEqualTo(1);
        // a token minted for a different viewer id is refused
        assertThat(events.ingest(List.of(imp(token(promo, "list", now, "someone-else"))), me, now).filtered())
                .isEqualTo(1);

        Map<String, Object> r = row(promo);
        assertThat(((Number) r.get("impressions")).longValue()).isZero();
        assertThat(((Number) r.get("filteredImpressions")).longValue()).isEqualTo(3);
        assertThat(((Number) row(pending).get("filteredImpressions")).longValue()).isEqualTo(1);
    }

    @Test
    void botsPrefetchAdminAndTheSalonsOwnTeamAreFilteredAndCountedSeparately() {
        long biz = salon("Ads Four", "AZ", "AZN");
        long promo = promo(biz, "ACTIVE");
        Instant now = Instant.now();
        String t = token(promo, "list", now, "");
        String ownerEmail = jdbc.queryForObject("SELECT u.email FROM users u JOIN businesses b ON b.owner_id = u.id WHERE b.id = ?",
                String.class, biz);

        assertThat(events.ingest(List.of(imp(t)), new Ctx("10.0.1.1", "Googlebot/2.1", false, false, "a", null, null), now).filtered()).isEqualTo(1);
        assertThat(events.ingest(List.of(imp(t)), new Ctx("10.0.1.2", CHROME, false, true, "b", null, null), now).filtered()).isEqualTo(1);
        assertThat(events.ingest(List.of(imp(t)), new Ctx("10.0.1.3", CHROME, true, false, "c", null, null), now).filtered()).isEqualTo(1);
        assertThat(events.ingest(List.of(imp(t)), new Ctx("10.0.1.4", CHROME, false, false, "d", null, "ADMIN"), now).filtered()).isEqualTo(1);
        assertThat(events.ingest(List.of(imp(t)), new Ctx("10.0.1.5", CHROME, false, false, "e", ownerEmail, "BUSINESS_OWNER"), now).filtered()).isEqualTo(1);

        Map<String, Object> r = row(promo);
        assertThat(((Number) r.get("impressions")).longValue()).isZero();
        assertThat(((Number) r.get("filteredInvalid")).longValue()).isEqualTo(5);
        assertThat(count("SELECT count(*) FROM promotion_events WHERE promotion_id = ? AND reason = 'own_account'", promo)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM promotion_events WHERE promotion_id = ? AND NOT valid", promo)).isEqualTo(5);
    }

    @Test
    void aSignedInCustomerWhoWasAnonymousBeforeIsStillOnePerson() {
        long biz = salon("Ads Five", "AZ", "AZN");
        long promo = promo(biz, "ACTIVE");
        Long cust = jdbc.queryForObject("INSERT INTO users (email, password_hash, first_name, last_name, role) "
                + "VALUES ('cust5@example.test', 'x', 'C', 'U', 'CUSTOMER') RETURNING id", Long.class);
        Instant now = Instant.now();
        String t = token(promo, "list", now, "");

        assertThat(events.ingest(List.of(imp(t)), human("10.0.2.1", "anon-5"), now).counted()).isEqualTo(1);
        // same browser, now signed in: same person inside the window
        assertThat(events.ingest(List.of(imp(t)), new Ctx("10.0.2.1", CHROME, false, false, "anon-5", "cust5@example.test", "CUSTOMER"),
                now.plusSeconds(30)).duplicates()).isEqualTo(1);
        assertThat(cust).isNotNull();
    }

    @Test
    void aClickNeedsAValidTokenDedupesPerViewerAndIsFlaggedWithoutAnImpression() {
        long promo = promo(salon("Ads Six", "AZ", "AZN"), "ACTIVE");
        Instant now = Instant.now();
        String t = token(promo, "list", now, "");

        // no impression first: counts, flagged
        Outcome c1 = events.ingest(List.of(click(t)), human("10.0.3.1", "anon-6"), now);
        Outcome c2 = events.ingest(List.of(click(t)), human("10.0.3.1", "anon-6"), now.plusSeconds(5));
        assertThat(c1.counted()).isEqualTo(1);
        assertThat(c2.duplicates()).isEqualTo(1);
        assertThat(events.ingest(List.of(click("v1.bad.token")), human("10.0.3.9", "x"), now).rejected()).isEqualTo(1);

        // impression then click: unflagged
        Ctx other = human("10.0.3.2", "anon-7");
        events.ingest(List.of(imp(t), click(t)), other, now.plusSeconds(1));

        Map<String, Object> r = row(promo);
        assertThat(((Number) r.get("clicks")).longValue()).isEqualTo(2);
        assertThat(((Number) r.get("flaggedClicks")).longValue()).isEqualTo(1);
        assertThat(((Number) r.get("ctr")).doubleValue()).isEqualTo(2.0); // 2 clicks / 1 impression, flagged one included
    }

    @Test
    void moreThanSixtyEventsAMinuteFromOneAddressAreDropped() {
        long promo = promo(salon("Ads Seven", "AZ", "AZN"), "ACTIVE");
        Instant now = Instant.now();
        String t = token(promo, "list", now, "");
        Ctx flood = human("10.0.4.1", "anon-8");
        List<EventIn> fifty = java.util.Collections.nCopies(50, imp(t));

        assertThat(events.ingest(fifty, flood, now).rateLimited()).isFalse();
        Outcome dropped = events.ingest(fifty, flood, now);
        assertThat(dropped.rateLimited()).isTrue();
        assertThat(dropped.counted()).isZero();
        // 50 attempts by one viewer are one impression, 49 duplicates
        Map<String, Object> r = row(promo);
        assertThat(((Number) r.get("impressions")).longValue()).isEqualTo(1);
    }

    @Test
    void aBookingIsCreditedToTheLastClickWithinSevenDays() {
        long biz = salon("Ads Eight", "AZ", "AZN");
        long promo = promo(biz, "ACTIVE");
        jdbc.update("INSERT INTO users (email, password_hash, first_name, last_name, role) "
                + "VALUES ('cust8@example.test', 'x', 'C', 'U', 'CUSTOMER')");
        Instant now = Instant.now();
        events.ingest(List.of(click(token(promo, "list", now.minusSeconds(3600), ""))), human("10.0.5.1", "anon-9"),
                now.minusSeconds(3600));

        Long credited = events.attributeBooking(biz, 9001L, null, "anon-9", now);
        assertThat(credited).isEqualTo(promo);
        // idempotent, and a stranger is not credited
        events.attributeBooking(biz, 9001L, null, "anon-9", now);
        assertThat(events.attributeBooking(biz, 9002L, null, "anon-other", now)).isNull();
        // a click older than seven days no longer counts
        assertThat(events.attributeBooking(biz, 9003L, null, "anon-9", now.plusSeconds(8L * 86400))).isNull();
        assertThat(count("SELECT count(*) FROM promotion_attributions WHERE promotion_id = ?", promo)).isEqualTo(1);
    }

    @Test
    void dailyBucketsFollowAsiaBakuMidnightNotUtc() {
        long promo = promo(salon("Ads Nine", "AZ", "AZN"), "ACTIVE");
        // 20:30 UTC is 00:30 the next day in Baku (UTC+4)
        Instant now = Instant.parse("2026-11-18T20:30:00Z");
        events.ingest(List.of(imp(token(promo, "list", now, ""))), human("10.0.6.1", "anon-10"), now);
        LocalDate day = jdbc.queryForObject("SELECT on_date FROM promotion_stats WHERE promotion_id = ?", LocalDate.class, promo);
        assertThat(day).isEqualTo(LocalDate.of(2026, 11, 19));
    }

    @Test
    void servingTokensCountsNothingAndOnlyRunningPromotionsGetOne() {
        long running = salon("Ads Ten", "AZ", "AZN");
        long other = salon("Ads Eleven", "AZ", "AZN");
        long promo = promo(running, "ACTIVE");
        Map<Long, String> issued = events.issueTokens(new java.util.LinkedHashMap<>(Map.of(running, 1, other, 2)), "search", "anon-11", Instant.now());

        assertThat(issued).containsOnlyKeys(running);
        Claims c = tokens.verify(issued.get(running)).orElseThrow();
        assertThat(c.promotionId()).isEqualTo(promo);
        assertThat(c.placement()).isEqualTo("search");
        assertThat(c.viewerKey()).isEqualTo(tokens.hash("anon", "anon-11"));
        assertThat(count("SELECT count(*) FROM promotion_events WHERE promotion_id = ?", promo)).isZero();
        assertThat(UUID.randomUUID()).isNotNull();
    }

    @Test
    void theReportCarriesTheMoneyFromOneQuery() {
        long biz = salon("Ads Twelve", "AZ", "AZN");
        long promo = promo(biz, "ACTIVE");
        Map<String, Object> r = row(promo);
        // 1 of 10 days elapsed (started a day ago): 10.00 spent, 90.00 left, 9 days left
        assertThat(new java.math.BigDecimal(r.get("spentAmount").toString())).isBetween(new java.math.BigDecimal("9.99"), new java.math.BigDecimal("10.05"));
        assertThat(new java.math.BigDecimal(r.get("remainingAmount").toString()).add(new java.math.BigDecimal(r.get("spentAmount").toString())))
                .isEqualByComparingTo("100.00");
        assertThat(r.get("daysLeft")).isEqualTo(9);
        assertThat(r.get("currency")).isEqualTo("AZN");
        assertThat(r.get("filteredInvalid")).isEqualTo(0L);
    }
}

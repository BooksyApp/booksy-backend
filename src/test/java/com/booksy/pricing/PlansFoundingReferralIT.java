package com.booksy.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.growth.service.PromotionService;
import com.booksy.growth.service.SalonReferralService;
import com.booksy.subscription.api.FoundingOfferApi;
import com.booksy.subscription.api.PlanAccessApi;
import com.booksy.subscription.service.FoundingService;
import com.booksy.subscription.service.PlanService;

/**
 * Plans as data, the founding offer (seat 101 is refused), the plan resolution rules, the
 * salon referral reward trigger (exactly once, at ten completed bookings) and the
 * per-country promotion floor — against the real schema, V125 included.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class PlansFoundingReferralIT {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired PlanAccessApi access;
    @Autowired PlanService plans;
    @Autowired FoundingOfferApi foundingApi;
    @Autowired FoundingService founding;
    @Autowired SalonReferralService referrals;
    @Autowired PromotionService promotions;

    @BeforeEach
    void clean() {
        completedSoFar = 0;
        jdbc.update("DELETE FROM salon_referrals");
        jdbc.update("DELETE FROM founding_memberships");
        jdbc.update("DELETE FROM business_plan_grants");
        jdbc.update("DELETE FROM business_subscriptions");
        jdbc.update("DELETE FROM appointments");
        jdbc.update("UPDATE platform_settings SET value = '100' WHERE key = 'founding.max_per_country'");
    }

    private long salon(String country) {
        Long id = jdbc.queryForObject("INSERT INTO businesses (name, status, country_code) "
                + "VALUES ('Salon', 'ACTIVE', ?) RETURNING id", Long.class, country);
        return id;
    }

    private long owner(String email) {
        Long id = jdbc.queryForObject("INSERT INTO users (email, password_hash, role) "
                + "VALUES (?, 'x', 'BUSINESS_OWNER') RETURNING id", Long.class, email);
        jdbc.update("UPDATE users SET referral_code = ? WHERE id = ?", "BQ" + String.format("%08X", id), id);
        return id;
    }

    // ---------------------------------------------------------------- seeded data

    @Test
    void plansAndPricesAreSeededPerCountry() {
        assertThat(plans.catalog("PL")).extracting(m -> m.get("key") + ":" + m.get("monthlyPrice") + ":" + m.get("currency"))
                .containsExactly("start:0.00:PLN", "pro:89.00:PLN", "studio:169.00:PLN");
        assertThat(plans.catalog("AZ")).extracting(m -> m.get("key") + ":" + m.get("monthlyPrice") + ":" + m.get("currency"))
                .containsExactly("start:0.00:AZN", "pro:29.00:AZN", "studio:59.00:AZN");
        // No price in a country that has none: not an invented one.
        assertThat(plans.catalog("DE")).extracting(m -> m.get("monthlyPrice")).containsOnlyNulls();
    }

    // ---------------------------------------------------------------- gating data

    @Test
    void aSalonWithNothingIsOnStartAndGatedFeaturesAreLocked() {
        long id = salon("PL");
        assertThat(access.effectivePlan(id)).isEqualTo("start");
        assertThat(access.hasFeature(id, "campaigns")).isFalse();
        assertThat(access.hasFeature(id, "roles")).isFalse();
        assertThat(access.hasFeature(id, "some_ungated_thing")).isTrue();
        assertThat(access.maxStaff(id)).isEqualTo(1);
        assertThat(access.requiredPlan("roles")).isEqualTo("studio");
    }

    @Test
    void aPaidOrAdminSubscriptionLiftsThePlan_andLegacyKeysMap() {
        long id = salon("PL");
        jdbc.update("INSERT INTO business_subscriptions (business_id, plan_key, status) VALUES (?, 'pro', 'ACTIVE')", id);
        assertThat(access.effectivePlan(id)).isEqualTo("pro");
        assertThat(access.hasFeature(id, "loyalty")).isTrue();
        assertThat(access.hasFeature(id, "roles")).isFalse();   // Studio only
        assertThat(access.maxStaff(id)).isEqualTo(3);

        jdbc.update("UPDATE business_subscriptions SET plan_key = 'premium' WHERE business_id = ?", id);
        assertThat(access.effectivePlan(id)).isEqualTo("studio");
        assertThat(access.hasFeature(id, "roles")).isTrue();

        jdbc.update("UPDATE business_subscriptions SET status = 'CANCELLED' WHERE business_id = ?", id);
        assertThat(access.effectivePlan(id)).isEqualTo("start");
    }

    @Test
    void anExpiredGrantNoLongerCounts_andARevokedOneNeither() {
        long id = salon("PL");
        long live = plans.insertGrant(id, "pro", "ADMIN", java.time.LocalDateTime.now().minusDays(1),
                java.time.LocalDateTime.now().plusDays(5), null, "t", "test");
        assertThat(access.effectivePlan(id)).isEqualTo("pro");
        plans.revokeGrant(id, live);
        assertThat(access.effectivePlan(id)).isEqualTo("start");
        plans.insertGrant(id, "pro", "ADMIN", java.time.LocalDateTime.now().minusDays(10),
                java.time.LocalDateTime.now().minusDays(1), null, "t", "test");
        assertThat(access.effectivePlan(id)).isEqualTo("start");
    }

    @Test
    void salonsThatExistedAtLaunchKeepPro() {
        // What V125 did for every existing salon, applied to a fresh row the same way.
        long id = salon("PL");
        jdbc.update("INSERT INTO business_plan_grants (business_id, plan_key, source, ends_at, max_staff) "
                + "SELECT id, 'pro', 'LEGACY', NULL, 10 FROM businesses WHERE id = ?", id);
        assertThat(access.effectivePlan(id)).isEqualTo("pro");
        assertThat(access.hasFeature(id, "campaigns")).isTrue();
        assertThat(access.maxStaff(id)).isEqualTo(10);   // never below what it could already have
    }

    // ---------------------------------------------------------------- founding

    @Test
    void foundingSeatGivesProForSixMonths_andRecordsTheDates() {
        long id = salon("AZ");
        assertThat(foundingApi.enrollIfEligible(id, "AZ")).isTrue();
        assertThat(access.effectivePlan(id)).isEqualTo("pro");
        var status = founding.statusFor(id);
        assertThat(status).isNotNull();
        assertThat(status.get("seatNo")).isEqualTo(1);
        assertThat(status.get("phase")).isEqualTo("FREE");
        assertThat(status.get("discountPercent")).isEqualTo(50);
        java.time.LocalDateTime free = ((java.sql.Timestamp) status.get("freeUntil")).toLocalDateTime();
        java.time.LocalDateTime disc = ((java.sql.Timestamp) status.get("discountUntil")).toLocalDateTime();
        assertThat(free).isBetween(java.time.LocalDateTime.now().plusMonths(6).minusMinutes(1),
                java.time.LocalDateTime.now().plusMonths(6).plusMinutes(1));
        assertThat(disc).isEqualTo(free.plusMonths(12));
        // Idempotent.
        assertThat(foundingApi.enrollIfEligible(id, "AZ")).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM founding_memberships", Integer.class)).isEqualTo(1);
    }

    @Test
    void theHundredAndFirstSalonInACountryGetsNoSeat_butAnotherCountryStillDoes() {
        for (int i = 1; i <= 100; i++) {
            assertThat(foundingApi.enrollIfEligible(salon("PL"), "PL")).as("seat %d", i).isTrue();
        }
        long late = salon("PL");
        assertThat(foundingApi.enrollIfEligible(late, "PL")).isFalse();
        assertThat(access.effectivePlan(late)).isEqualTo("start");
        assertThat(founding.statusFor(late)).isNull();

        // Seats are per country.
        assertThat(foundingApi.enrollIfEligible(salon("AZ"), "AZ")).isTrue();
        assertThat(jdbc.queryForObject("SELECT MAX(seat_no) FROM founding_memberships WHERE country_code = 'PL'",
                Integer.class)).isEqualTo(100);
    }

    @Test
    void theCapIsASetting_andALaunchDaySalonDoesNotTakeASeat() {
        jdbc.update("UPDATE platform_settings SET value = '2' WHERE key = 'founding.max_per_country'");
        long legacy = salon("PL");
        jdbc.update("INSERT INTO business_plan_grants (business_id, plan_key, source) VALUES (?, 'pro', 'LEGACY')", legacy);
        assertThat(foundingApi.enrollIfEligible(legacy, "PL")).isFalse();   // keeps Pro, burns no seat

        assertThat(foundingApi.enrollIfEligible(salon("PL"), "PL")).isTrue();
        assertThat(foundingApi.enrollIfEligible(salon("PL"), "PL")).isTrue();
        assertThat(foundingApi.enrollIfEligible(salon("PL"), "PL")).isFalse();
    }

    @Test
    void revokingASeatEndsTheProGrant_andKeepsTheSeatNumberTaken() {
        long id = salon("PL");
        foundingApi.enrollIfEligible(id, "PL");
        founding.revoke(id, "tester");
        assertThat(access.effectivePlan(id)).isEqualTo("start");
        assertThat(foundingApi.enrollIfEligible(id, "PL")).isFalse();   // revoked stays revoked
        long next = salon("PL");
        foundingApi.enrollIfEligible(next, "PL");
        assertThat(founding.statusFor(next).get("seatNo")).isEqualTo(2);
    }

    // ---------------------------------------------------------------- salon referral

    private int completedSoFar = 0;

    private void completed(long businessId, int count) {
        Long staff = jdbc.queryForList("SELECT id FROM staff WHERE business_id = ?", Long.class, businessId)
                .stream().findFirst().orElseGet(() -> jdbc.queryForObject(
                        "INSERT INTO staff (business_id, name) VALUES (?, 's') RETURNING id", Long.class, businessId));
        Long service = jdbc.queryForList("SELECT id FROM services WHERE business_id = ?", Long.class, businessId)
                .stream().findFirst().orElseGet(() -> jdbc.queryForObject(
                        "INSERT INTO services (business_id, name, price) VALUES (?, 'x', 0) RETURNING id", Long.class, businessId));
        for (int i = 0; i < count; i++) {
            jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, appointment_date, start_time, end_time, status) "
                    + "VALUES (?, ?, ?, ?, '10:00', '11:00', 'COMPLETED')", businessId, staff, service,
                    LocalDate.of(2027, 1, 1).plusDays(completedSoFar++));
        }
    }

    @Test
    void bothSalonsGetAFreeMonthWhenTheReferredOneCompletesTenBookings_exactlyOnce() {
        long referrerOwner = owner("ref-owner@x.test");
        long referrerBiz = salon("PL");
        jdbc.update("UPDATE businesses SET owner_id = ? WHERE id = ?", referrerOwner, referrerBiz);
        String code = jdbc.queryForObject("SELECT referral_code FROM users WHERE id = ?", String.class, referrerOwner);

        long newOwner = owner("new-owner@x.test");
        long newBiz = salon("PL");
        jdbc.update("UPDATE businesses SET owner_id = ? WHERE id = ?", newOwner, newBiz);
        assertThat(referrals.linkReferredSalon(newBiz, newOwner, code)).isTrue();
        long referralId = jdbc.queryForObject("SELECT id FROM salon_referrals", Long.class);

        completed(newBiz, 9);
        assertThat(referrals.settle(referralId)).isFalse();
        assertThat(access.effectivePlan(referrerBiz)).isEqualTo("start");

        completed(newBiz, 1);   // the tenth
        assertThat(referrals.settle(referralId)).isTrue();
        assertThat(referrals.settle(referralId)).isFalse();   // not twice

        assertThat(access.effectivePlan(referrerBiz)).isEqualTo("pro");
        assertThat(access.effectivePlan(newBiz)).isEqualTo("pro");
        assertThat(jdbc.queryForObject("SELECT status FROM salon_referrals WHERE id = ?", String.class, referralId))
                .isEqualTo("REWARDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_plan_grants WHERE source = 'REFERRAL'",
                Integer.class)).isEqualTo(2);

        var summary = referrals.summaryFor(referrerBiz);
        assertThat(summary.get("freeMonthsEarned")).isEqualTo(1);
        assertThat(summary.get("code")).isEqualTo(code);
    }

    @Test
    void aSecondRewardStacksAfterTheFirst() {
        long id = salon("PL");
        plans.grantFreeMonth(id, "REFERRAL", "one");
        plans.grantFreeMonth(id, "REFERRAL", "two");
        java.time.LocalDateTime latest = jdbc.queryForObject(
                "SELECT MAX(ends_at) FROM business_plan_grants WHERE business_id = ?", java.sql.Timestamp.class, id)
                .toLocalDateTime();
        assertThat(latest).isAfter(java.time.LocalDateTime.now().plusDays(59));
    }

    @Test
    void youCannotReferYourselfOrUseAnUnknownCode() {
        long o = owner("self@x.test");
        long b = salon("PL");
        jdbc.update("UPDATE businesses SET owner_id = ? WHERE id = ?", o, b);
        String code = jdbc.queryForObject("SELECT referral_code FROM users WHERE id = ?", String.class, o);
        assertThat(referrals.linkReferredSalon(b, o, code)).isFalse();
        assertThat(referrals.linkReferredSalon(b, o, "BQNOPE")).isFalse();
        assertThat(referrals.linkReferredSalon(b, o, null)).isFalse();
    }

    // ---------------------------------------------------------------- promotions floor

    @Test
    void promotionFloorIsPerCountry_withTheGlobalOneAsFallback() {
        long pl = salon("PL");
        long az = salon("AZ");
        long de = salon("DE");
        assertThat(promotions.minDailyFor(pl)).isEqualByComparingTo(new BigDecimal("10"));
        assertThat(promotions.minDailyFor(az)).isEqualByComparingTo(new BigDecimal("3"));
        assertThat(promotions.minDailyFor(de)).isEqualByComparingTo(new BigDecimal("5"));   // global
        jdbc.update("INSERT INTO platform_settings (key, value) VALUES ('promotions.min_daily.DE', '7') "
                + "ON CONFLICT (key) DO UPDATE SET value = '7'");
        assertThat(promotions.minDailyFor(de)).isEqualByComparingTo(new BigDecimal("7"));
    }
}

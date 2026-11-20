package com.booksy.payment.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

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

import com.booksy.booking.service.PaymentService;
import com.booksy.booking.service.PaymentWebhookService;

/**
 * Online payments: booqi collects, then owes the salon gross minus commission. Commission math and
 * rounding (HALF_UP to 0.01), the rate precedence (salon override, platform, legacy wallet), the
 * proportional refund reversal, webhook replays, and that pay-at-salon money never creates an item.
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
class OnlineCommissionTest {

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
    @Autowired SettlementService settlement;
    @Autowired PaymentWebhookService webhook;
    @Autowired PaymentService payments;
    @Autowired com.booksy.booking.service.PaymentConfirmationService confirmation;

    private static final long SALON = 9811;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM settlement_items");
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Online Salon', 'ACTIVE') ON CONFLICT (id) DO NOTHING", SALON);
        jdbc.update("UPDATE businesses SET commission_percent_override = NULL WHERE id = ?", SALON);
        setPlatform("10");
    }

    private void setPlatform(String v) {
        jdbc.update("INSERT INTO platform_settings (key, value) VALUES ('platform.commission_percent', ?) "
                + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value", v);
    }

    private Map<String, Object> only(String kind) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM settlement_items WHERE business_id = ? AND kind = ? ORDER BY id", SALON, kind);
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    private static BigDecimal bd(Object v) {
        return ((BigDecimal) v).setScale(2);
    }

    @Test
    void commissionIsGrossTimesPercentRoundedHalfUpAndNetAddsUp() {
        settlement.recordOnlinePayment(SALON, null, "pi_a", "pay:pi_a:1", new BigDecimal("33.33"));
        Map<String, Object> r = only("PAYMENT");
        assertThat(bd(r.get("commission_amount"))).isEqualTo(new BigDecimal("3.33"));   // 3.333 -> 3.33
        assertThat(bd(r.get("net_amount"))).isEqualTo(new BigDecimal("30.00"));
        assertThat(r.get("source")).isEqualTo("ONLINE");
        assertThat(r.get("status")).isEqualTo("PENDING");

        jdbc.update("DELETE FROM settlement_items");
        settlement.recordOnlinePayment(SALON, null, "pi_b", "pay:pi_b:1", new BigDecimal("12.35"));
        r = only("PAYMENT");
        assertThat(bd(r.get("commission_amount"))).isEqualTo(new BigDecimal("1.24"));   // 1.235 -> 1.24 (half up)
        assertThat(bd(r.get("net_amount"))).isEqualTo(new BigDecimal("11.11"));
    }

    @Test
    void rateIsSalonOverrideThenPlatformThenLegacyWalletThenZero() {
        assertThat(settlement.percentFor(SALON)).isEqualByComparingTo("10");
        jdbc.update("UPDATE businesses SET commission_percent_override = 0 WHERE id = ?", SALON);
        assertThat(settlement.percentFor(SALON)).isEqualByComparingTo("0");           // 0 is a real agreement
        jdbc.update("UPDATE businesses SET commission_percent_override = 7.5 WHERE id = ?", SALON);
        assertThat(settlement.percentFor(SALON)).isEqualByComparingTo("7.5");
        jdbc.update("UPDATE businesses SET commission_percent_override = NULL WHERE id = ?", SALON);

        setPlatform("");
        jdbc.update("UPDATE platform_settings SET value = '4' WHERE key = 'wallet.commission_percent'");
        assertThat(settlement.percentFor(SALON)).isEqualByComparingTo("4");           // legacy fallback
        jdbc.update("UPDATE platform_settings SET value = '0' WHERE key = 'wallet.commission_percent'");
        assertThat(settlement.percentFor(SALON)).isEqualByComparingTo("0");
    }

    @Test
    void replayedPaymentBooksOnce() {
        for (int i = 0; i < 3; i++) {
            settlement.recordOnlinePayment(SALON, null, "pi_c", "pay:pi_c:5", new BigDecimal("50.00"));
        }
        assertThat(only("PAYMENT").get("gross_amount")).isEqualTo(new BigDecimal("50.00"));
    }

    @Test
    void refundReversesCommissionProportionallyAndTheLastOneTakesTheRemainder() {
        settlement.recordOnlinePayment(SALON, null, "pi_d", "pay:pi_d:1", new BigDecimal("33.33"));   // commission 3.33
        settlement.recordOnlineRefund("pi_d", new BigDecimal("10.00"), "re_1");
        settlement.recordOnlineRefund("pi_d", new BigDecimal("10.00"), "re_1");                        // replay: nothing
        List<Map<String, Object>> rf = jdbc.queryForList(
                "SELECT * FROM settlement_items WHERE kind = 'REFUND' AND payment_intent = 'pi_d' ORDER BY id");
        assertThat(rf).hasSize(1);
        assertThat(bd(rf.get(0).get("gross_amount"))).isEqualTo(new BigDecimal("-10.00"));
        assertThat(bd(rf.get(0).get("commission_amount"))).isEqualTo(new BigDecimal("-1.00"));        // 10 x 3.33 / 33.33 = 0.9991 -> 1.00
        assertThat(bd(rf.get(0).get("net_amount"))).isEqualTo(new BigDecimal("-9.00"));

        settlement.recordOnlineRefund("pi_d", null, "re_2");                                           // the rest: 23.33
        BigDecimal gross = jdbc.queryForObject("SELECT SUM(gross_amount) FROM settlement_items WHERE payment_intent = 'pi_d'", BigDecimal.class);
        BigDecimal comm = jdbc.queryForObject("SELECT SUM(commission_amount) FROM settlement_items WHERE payment_intent = 'pi_d'", BigDecimal.class);
        BigDecimal net = jdbc.queryForObject("SELECT SUM(net_amount) FROM settlement_items WHERE payment_intent = 'pi_d'", BigDecimal.class);
        assertThat(gross).isEqualByComparingTo("0");
        assertThat(comm).isEqualByComparingTo("0");   // commission fully reversed, no rounding drift
        assertThat(net).isEqualByComparingTo("0");

        settlement.recordOnlineRefund("pi_d", new BigDecimal("5.00"), "re_3");                         // nothing left: no item
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM settlement_items WHERE payment_intent = 'pi_d'", Integer.class)).isEqualTo(3);
    }

    @Test
    void refundOfSomethingThatWasNeverPaidOnlineCreatesNoItem() {
        settlement.recordOnlineRefund("pi_unknown", new BigDecimal("5.00"), "re_x");
        // The shared refund entry point does the same for an intent with no payable.
        payments.refund("pi_unknown", new BigDecimal("5.00"), "test", "k-unknown");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM settlement_items", Integer.class)).isZero();
    }

    private long appointment(String price, String deposit) {
        return jdbc.queryForObject("INSERT INTO appointments (business_id, appointment_date, start_time, end_time, status, "
                + "price, deposit_amount, client_name) VALUES (?, CURRENT_DATE, TIME '10:00', TIME '11:00', 'PENDING', ?::numeric, ?::numeric, 'Test') "
                + "RETURNING id", Long.class, SALON, price, deposit);
    }

    private static String event(String id, String type, long appt, String intent, String paymentType) {
        return "{\"id\":\"" + id + "\",\"type\":\"" + type + "\",\"data\":{\"object\":{\"payment_intent\":\"" + intent
                + "\",\"metadata\":{\"bookingId\":\"" + appt + "\",\"businessId\":\"" + SALON + "\""
                + (paymentType == null ? "" : ",\"paymentType\":\"" + paymentType + "\"") + "}}}}";
    }

    @Test
    void webhookPaymentBooksPayableAndReplaysAndRedeliveriesDoNotDoubleIt() {
        long appt = appointment("40.00", "0");
        webhook.process(event("evt_w1", "checkout.session.completed", appt, "pi_w", null));
        webhook.process(event("evt_w1", "checkout.session.completed", appt, "pi_w", null));               // same event replayed
        webhook.process(event("evt_w2", "checkout.session.async_payment_succeeded", appt, "pi_w", null)); // another event, same payment
        Map<String, Object> r = only("PAYMENT");
        assertThat(bd(r.get("gross_amount"))).isEqualTo(new BigDecimal("40.00"));
        assertThat(bd(r.get("commission_amount"))).isEqualTo(new BigDecimal("4.00"));
        assertThat(bd(r.get("net_amount"))).isEqualTo(new BigDecimal("36.00"));
        assertThat(r.get("payment_intent")).isEqualTo("pi_w");
        assertThat(r.get("sale_id")).isNotNull();   // linked to the sale the webhook recorded

        // A full refund through the shared entry point offsets it to zero, commission included.
        payments.refund("pi_w", null, "customer asked", "k-w");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(net_amount),0) FROM settlement_items WHERE business_id = ?",
                BigDecimal.class, SALON)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(commission_amount),0) FROM settlement_items WHERE business_id = ?",
                BigDecimal.class, SALON)).isEqualByComparingTo("0");
    }

    @Test
    void webhookDepositBooksOnlyTheDeposit() {
        long appt = appointment("80.00", "20.00");
        webhook.process(event("evt_d1", "checkout.session.completed", appt, "pi_dep", "deposit"));
        Map<String, Object> r = only("PAYMENT");
        assertThat(bd(r.get("gross_amount"))).isEqualTo(new BigDecimal("20.00"));
        assertThat(bd(r.get("commission_amount"))).isEqualTo(new BigDecimal("2.00"));
    }

    @Test
    void payAtSalonCreatesNoPayableAndNoCommission() {
        long service = jdbc.queryForObject("INSERT INTO services (business_id, name, duration, price) VALUES (?, 'Cut', 30, 25) RETURNING id",
                Long.class, SALON);
        Map<String, Object> body = new java.util.HashMap<>();
        body.put("businessId", (int) SALON);
        body.put("paymentMethod", "CASH");
        Map<String, Object> item = new java.util.HashMap<>();
        item.put("serviceId", (int) service);
        item.put("quantity", 1);
        body.put("items", new java.util.ArrayList<>(List.of(item)));
        Map<String, Object> out = confirmation.confirmPayment(body, "k-salon-" + System.nanoTime());
        assertThat(out.get("saleId")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM settlement_items WHERE business_id = ?", Integer.class, SALON)).isZero();
    }
}

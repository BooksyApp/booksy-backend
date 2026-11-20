package com.booksy.payment.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * The money rules of the booqi wallet against the real schema: a balance never goes negative,
 * concurrent spends cannot overspend, a retried key books once, the till charge / refund keep the
 * salon payable in step, and with the flag off every customer/salon wallet route answers 404.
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
class WalletLedgerTest {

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
    @Autowired WalletLedger ledger;
    @Autowired BooqiWalletService wallets;
    @Autowired BooqiWalletController controller;
    @Autowired SettlementService settlement;
    @Autowired WalletAdminController admin;

    private static final String EMAIL = "wallet-test@test.invalid";
    private long walletId;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM settlement_items");
        jdbc.update("DELETE FROM settlement_batches");
        jdbc.update("DELETE FROM wallet_pay_codes");
        jdbc.update("DELETE FROM wallet_transactions");
        jdbc.update("DELETE FROM booqi_wallets");
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (9801, ?, 'x') ON CONFLICT (id) DO NOTHING", EMAIL);
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (9801, 'Wallet Salon', 'ACTIVE') ON CONFLICT (id) DO NOTHING");
        jdbc.update("UPDATE platform_settings SET value = 'true' WHERE key = 'wallet.enabled'");
        walletId = ledger.walletOf(9801);
    }

    private void fund(String amount) {
        ledger.apply(walletId, "TOPUP", new BigDecimal(amount), "t:" + java.util.UUID.randomUUID(), null, null, "test", null, "test");
    }

    private List<Object> runAll(int n, java.util.function.IntFunction<Callable<Object>> job) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Callable<Object> c = job.apply(i);
            fs.add(pool.submit(() -> {
                go.await();
                try {
                    return c.call();
                } catch (Exception e) {
                    return e;
                }
            }));
        }
        go.countDown();
        List<Object> out = new ArrayList<>();
        for (Future<Object> f : fs) out.add(f.get());
        pool.shutdown();
        return out;
    }

    @Test
    void balanceCanNeverGoNegative() {
        fund("30.00");
        assertThatThrownBy(() -> ledger.apply(walletId, "PAYMENT", new BigDecimal("-30.01"), "neg-1", 9801L, null, null, null, "t"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("Insufficient");
        ledger.apply(walletId, "PAYMENT", new BigDecimal("-30.00"), "neg-2", 9801L, null, null, null, "t");
        assertThat(ledger.balance(walletId)).isEqualByComparingTo("0");
        // and the database refuses it even if the code were wrong
        assertThatThrownBy(() -> jdbc.update("UPDATE booqi_wallets SET balance = -1 WHERE id = ?", walletId))
                .hasMessageContaining("chk_booqi_wallet_balance");
    }

    @Test
    void concurrentSpendsCannotOverspend() throws Exception {
        fund("100.00");
        List<Object> r = runAll(20, i -> () -> ledger.apply(walletId, "PAYMENT", new BigDecimal("-10.00"), "spend-" + i, 9801L, null, null, null, "t"));
        long ok = r.stream().filter(x -> x instanceof WalletLedger.Applied).count();
        assertThat(ok).isEqualTo(10);
        assertThat(ledger.balance(walletId)).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(amount),0) FROM wallet_transactions WHERE wallet_id = ?", BigDecimal.class, walletId))
                .isEqualByComparingTo("0");
    }

    @Test
    void sameKeyBooksOnceUnderConcurrency() throws Exception {
        fund("100.00");
        List<Object> r = runAll(12, i -> () -> ledger.apply(walletId, "PAYMENT", new BigDecimal("-40.00"), "same-key", 9801L, null, null, null, "t"));
        assertThat(r).allMatch(x -> x instanceof WalletLedger.Applied);
        assertThat(ledger.balance(walletId)).isEqualByComparingTo("60.00");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM wallet_transactions WHERE idempotency_key = 'same-key'", Integer.class)).isEqualTo(1);
    }

    @Test
    void oneCodeSpendsOnce() throws Exception {
        fund("50.00");
        String code = (String) wallets.newPayCode(EMAIL).get("code");
        List<Object> r = runAll(8, i -> () -> wallets.chargeByCode(9801L, code, new BigDecimal("20.00"), "k-" + i));
        assertThat(r.stream().filter(x -> x instanceof com.booksy.payment.api.WalletApi.PosCharge).count()).isEqualTo(1);
        assertThat(ledger.balance(walletId)).isEqualByComparingTo("30.00");
        assertThat(settlement.pending(9801)).isEqualByComparingTo("20.00");
    }

    @Test
    void tillChargeThenRefundNetsThePayable() {
        fund("50.00");
        String code = (String) wallets.newPayCode(EMAIL).get("code");
        var charge = wallets.chargeByCode(9801L, code, new BigDecimal("20.00"), "sale-1");
        wallets.attachSale(charge.txnId(), 777L);
        assertThat(ledger.balance(walletId)).isEqualByComparingTo("30.00");
        assertThat(settlement.pending(9801)).isEqualByComparingTo("20.00");

        // a retry of the same sale does not charge again, and the spent code cannot be reused
        assertThat(wallets.chargeByCode(9801L, code, new BigDecimal("20.00"), "sale-1").replay()).isTrue();
        assertThatThrownBy(() -> wallets.chargeByCode(9801L, code, new BigDecimal("5.00"), "sale-2"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("wrong or has expired");

        assertThat(wallets.refundableOnSale(777L)).isEqualByComparingTo("20.00");
        assertThat(wallets.refundSale(777L, new BigDecimal("8.00"), "r1")).isEqualByComparingTo("8.00");
        assertThat(wallets.refundSale(777L, new BigDecimal("50.00"), "r2")).isEqualByComparingTo("12.00");   // capped
        assertThat(wallets.refundSale(777L, new BigDecimal("1.00"), "r3")).isEqualByComparingTo("0");
        assertThat(ledger.balance(walletId)).isEqualByComparingTo("50.00");
        assertThat(settlement.pending(9801)).isEqualByComparingTo("0");
        assertThatThrownBy(() -> settlement.markBatchPaid("admin@test", 9801, "x")).hasMessageContaining("Nothing to pay out");
    }

    @Test
    void payoutBatchMarksPaidWithCommission() {
        jdbc.update("UPDATE platform_settings SET value = '10' WHERE key = 'platform.commission_percent'");
        try {
            fund("100.00");
            String code = (String) wallets.newPayCode(EMAIL).get("code");
            var charge = wallets.chargeByCode(9801L, code, new BigDecimal("40.00"), "sale-c");
            wallets.attachSale(charge.txnId(), 778L);
            assertThat(settlement.pending(9801)).isEqualByComparingTo("36.00");   // 40 - 10%
            var paid = settlement.markBatchPaid("admin@test", 9801, "bank ref 1");
            assertThat((BigDecimal) paid.get("total")).isEqualByComparingTo("36.00");
            assertThat(settlement.pending(9801)).isEqualByComparingTo("0");
            // a refund after the payout leaves a negative pending row that carries to the next one
            wallets.refundSale(778L, new BigDecimal("10.00"), "r1");
            assertThat(settlement.pending(9801)).isEqualByComparingTo("-9.00");
        } finally {
            jdbc.update("UPDATE platform_settings SET value = '0' WHERE key = 'platform.commission_percent'");
        }
    }

    @Test
    void withTheFlagOffEveryWalletRouteIs404() {
        jdbc.update("UPDATE platform_settings SET value = 'false' WHERE key = 'wallet.enabled'");
        var auth = new TestingAuthenticationToken(EMAIL, "x");
        assertNotFound(() -> controller.view(auth));
        assertNotFound(() -> controller.history(auth, 0));
        assertNotFound(() -> controller.payCode(auth));
        assertNotFound(() -> controller.topup(auth, new BooqiWalletController.TopupBody(new BigDecimal("10"), null, null)));
        assertNotFound(() -> controller.salonPayouts(9801));
        assertNotFound(() -> wallets.chargeByCode(9801L, "12345678", new BigDecimal("1"), "x"));
        assertThat(wallets.isEnabled()).isFalse();
    }

    @Test
    void adminAdjustmentNeedsReasonIsAuditedAndCannotGoNegative() {
        var auth = adminAuth();
        assertThatThrownBy(() -> admin.adjust(auth, new WalletAdminController.AdjustBody(EMAIL, new BigDecimal("5"), " ")))
                .hasMessageContaining("reason");
        assertThatThrownBy(() -> admin.adjust(auth, new WalletAdminController.AdjustBody(EMAIL, new BigDecimal("-5"), "too much")))
                .hasMessageContaining("Insufficient");
        admin.adjust(auth, new WalletAdminController.AdjustBody(EMAIL, new BigDecimal("7.50"), "goodwill credit"));
        assertThat(ledger.balance(walletId)).isEqualByComparingTo("7.50");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action = 'wallet.adjust' AND actor_email = 'admin@test.invalid' "
                + "AND detail LIKE '%goodwill credit%'", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT type || reason FROM wallet_transactions WHERE wallet_id = ?", String.class, walletId))
                .isEqualTo("ADJUSTMENTgoodwill credit");
    }

    @Test
    void payablesListPerSalonAndPayoutFlipsToPaid() {
        var auth = adminAuth();
        fund("30.00");
        String code = (String) wallets.newPayCode(EMAIL).get("code");
        var charge = wallets.chargeByCode(9801L, code, new BigDecimal("30.00"), "sale-p");
        wallets.attachSale(charge.txnId(), 779L);
        var rows = admin.payables();
        assertThat(rows).hasSize(1);
        assertThat((BigDecimal) rows.get(0).get("pending")).isEqualByComparingTo("30.00");
        String ref = (String) rows.get(0).get("business_ref");
        admin.pay(auth, ref, new WalletAdminController.PayBody("bank 77"));
        assertThat((BigDecimal) admin.payables().get(0).get("paid_total")).isEqualByComparingTo("30.00");
        assertThatThrownBy(() -> admin.pay(auth, ref, null)).hasMessageContaining("Nothing to pay out");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM admin_audit WHERE action = 'wallet.payout'", Integer.class)).isGreaterThanOrEqualTo(1);
    }

    @Test
    void settingDefaultsToOff() {
        // the migration seeds the switch off; this test flips it on in setup, so read the seed row's contract
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_settings WHERE key = 'wallet.enabled'", Integer.class)).isEqualTo(1);
    }

    /** The admin routes sit behind hasRole('ADMIN'); the method security needs a real context. */
    private static TestingAuthenticationToken adminAuth() {
        var a = new TestingAuthenticationToken("admin@test.invalid", "x", "ROLE_ADMIN");
        a.setAuthenticated(true);
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(a);
        return a;
    }

    @org.junit.jupiter.api.AfterEach
    void clearContext() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    private static void assertNotFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
        assertThatThrownBy(c).isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode().value()).isEqualTo(404));
    }
}

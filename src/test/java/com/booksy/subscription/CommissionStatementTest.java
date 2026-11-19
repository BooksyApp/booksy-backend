package com.booksy.subscription;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.booksy.platform.pricing.PricingService;
import com.booksy.subscription.service.CommissionStatementService;

/**
 * Month-end commission: idempotent per month, and only the FIRST appointment of a client the
 * marketplace brought (a completed one) is commissioned.
 */
class CommissionStatementTest extends BillingTestBase {

    private static final YearMonth SEPT = YearMonth.of(2026, 9);

    @Autowired CommissionStatementService commissions;
    @Autowired PricingService pricing;

    @BeforeEach
    void rate() {
        pricing.saveCommission("test", "AZ", new BigDecimal("10"));
    }

    private long staff(long biz) {
        return jdbc.queryForObject("INSERT INTO staff (business_id, name) VALUES (?, 'S') RETURNING id", Long.class, biz);
    }

    private long service(long biz) {
        return jdbc.queryForObject("INSERT INTO services (business_id, name, price) VALUES (?, 'Cut', 100) RETURNING id", Long.class, biz);
    }

    private long client(long biz, String name) {
        return jdbc.queryForObject("INSERT INTO clients (business_id, first_name) VALUES (?, ?) RETURNING id", Long.class, biz, name);
    }

    private void appt(long biz, long staff, long service, long client, String date, String source, String status, int price) {
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, client_id, appointment_date, start_time, end_time, "
                + "status, client_email, price, booking_source) VALUES (?,?,?,?,?::date, TIME '10:00', TIME '11:00', ?, 'c@x.test', ?, ?)",
                biz, staff, service, client, date, status, price, source);
    }

    /** Four clients covering every rule; the expected September commission is 10% of 150 = 15. */
    private long seed(String name) {
        long biz = salon(name, "AZ", "AZN");
        long st = staff(biz);
        long sv = service(biz);
        long a = client(biz, "A");
        long b = client(biz, "B");
        long c = client(biz, "C");
        long d = client(biz, "D");
        appt(biz, st, sv, a, "2026-09-05", "web_marketplace", "COMPLETED", 100);   // new via marketplace: counted
        appt(biz, st, sv, a, "2026-09-20", "web_marketplace", "COMPLETED", 100);   // repeat visit: not counted
        appt(biz, st, sv, b, "2026-09-02", "walk_in", "COMPLETED", 80);            // came on their own
        appt(biz, st, sv, b, "2026-09-10", "web_marketplace", "COMPLETED", 80);    // not new any more: not counted
        appt(biz, st, sv, c, "2026-09-12", "web_marketplace", "CANCELLED", 70);    // cancelled first: ignored
        appt(biz, st, sv, c, "2026-09-15", "web_marketplace", "COMPLETED", 50);    // first real visit: counted
        appt(biz, st, sv, d, "2026-08-28", "web_marketplace", "COMPLETED", 90);    // other month
        appt(biz, st, sv, d, "2026-09-25", "web_marketplace", "CONFIRMED", 90);    // not completed
        return biz;
    }

    private Map<String, Object> statement(long biz) {
        return jdbc.queryForMap("SELECT * FROM commission_statements WHERE business_id = ? AND period = '2026-09-01'", biz);
    }

    @Test
    void onlyNewMarketplaceClientsFirstVisitIsCounted() {
        long biz = seed("Cm One");

        commissions.runForMonth(SEPT);

        Map<String, Object> st = statement(biz);
        assertThat(st.get("bookings_count")).isEqualTo(2);
        assertThat((BigDecimal) st.get("base_amount")).isEqualByComparingTo("150");
        assertThat((BigDecimal) st.get("commission_amount")).isEqualByComparingTo("15");
        assertThat((BigDecimal) st.get("pct")).isEqualByComparingTo("10");
    }

    @Test
    void runningTheMonthAgainChangesNothingAndBillsOnce() {
        long biz = seed("Cm Two");

        commissions.runForMonth(SEPT);
        long items = provider.count("ii");
        commissions.runForMonth(SEPT);
        commissions.runForMonth(SEPT);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM commission_statements WHERE business_id = ? AND period = '2026-09-01'",
                Integer.class, biz)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM commission_statement_lines l JOIN commission_statements s ON s.id = l.statement_id "
                + "WHERE s.business_id = ?", Integer.class, biz)).isEqualTo(2);
        assertThat(provider.count("ii")).isEqualTo(items);   // no second provider write
        assertThat(statement(biz).get("status")).isEqualTo("INVOICED");
    }

    @Test
    void aSalonWithoutASubscriptionGetsAStandaloneInvoice() {
        long biz = seed("Cm Three");

        commissions.runForMonth(SEPT);

        Map<String, Object> st = statement(biz);
        assertThat(st.get("invoice_mode")).isEqualTo("INVOICE");
        assertThat(provider.count("in")).isGreaterThanOrEqualTo(1);
    }

    @Test
    void aSubscriberGetsAnInvoiceItemOnTheNextSubscriptionInvoice() {
        long biz = seed("Cm Four");
        long plan = jdbc.queryForObject("INSERT INTO billing_plans (country_code, plan_key, name_az, monthly_price, currency) "
                + "VALUES ('AZ', 'cm4', 'Pro', 29, 'AZN') RETURNING id", Long.class);
        jdbc.update("INSERT INTO business_subscriptions (business_id, plan_key, plan_id, status, stripe_subscription_id) "
                + "VALUES (?, 'cm4', ?, 'ACTIVE', 'sub_cm4')", biz, plan);
        long invoicesBefore = provider.count("in");

        commissions.runForMonth(SEPT);

        assertThat(statement(biz).get("invoice_mode")).isEqualTo("ITEM");
        assertThat(provider.count("in")).isEqualTo(invoicesBefore);   // no standalone invoice for this salon
    }

    @Test
    void aCountryWithNoCommissionSetCreatesNoStatement() {
        long biz = salon("Cm Five", "PL", "PLN");
        long st = staff(biz);
        long sv = service(biz);
        appt(biz, st, sv, client(biz, "Z"), "2026-09-05", "web_marketplace", "COMPLETED", 100);

        commissions.runForMonth(SEPT);

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM commission_statements WHERE business_id = ?", Integer.class, biz)).isZero();
    }

    @Test
    void aProviderOutageLeavesTheStatementPendingAndTheNextRunBillsIt() {
        long biz = seed("Cm Six");
        provider.enabled = false;

        commissions.runForMonth(SEPT);
        assertThat(statement(biz).get("status")).isEqualTo("PENDING");

        provider.enabled = true;
        commissions.billPending();

        assertThat(statement(biz).get("status")).isEqualTo("INVOICED");
    }

    @Test
    void theHubSeesOnlyItsOwnStatement() {
        long mine = seed("Cm Seven");
        long theirs = seed("Cm Eight");
        commissions.runForMonth(SEPT);

        assertThat(commissions.statement(mine, SEPT)).isNotNull();
        List<Map<String, Object>> mineList = commissions.statements(mine);
        assertThat(mineList).hasSize(1);
        // The statement of the other salon is not reachable through this salon's id.
        Object theirPublicId = jdbc.queryForObject("SELECT public_id::text FROM commission_statements WHERE business_id = ?", String.class, theirs);
        assertThat(mineList.get(0).get("id")).isNotEqualTo(theirPublicId);
        assertThat(commissions.statement(mine, YearMonth.of(2026, 8))).isNull();
    }
}

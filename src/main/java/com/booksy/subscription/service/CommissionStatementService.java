package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.booksy.platform.payments.billing.BillingCustomers;
import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.pricing.PricingService;

/**
 * Marketplace commission, billed at month end.
 *
 * <h2>What is commissionable</h2>
 * A completed appointment that (a) was booked through the marketplace ({@code booking_source =
 * 'web_marketplace'}) and (b) is the client's FIRST non-cancelled appointment at that salon, i.e. a
 * new client the marketplace brought. Repeat visits by that client are the salon's own and are
 * never commissioned. The rate is the country's {@code marketplaceNewClientPct} (admin, default 0).
 *
 * <h2>Idempotency</h2>
 * One statement per salon per month ({@code UNIQUE (business_id, period)}) and each appointment
 * appears on at most one statement ({@code UNIQUE (appointment_id)}), so re-running a month adds
 * nothing. The provider write is keyed {@code commission-<salon>-<month>}, so a retry after a
 * crash between the provider call and our own update does not double-bill.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CommissionStatementService {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final PricingService pricing;
    private final BillingProvider provider;
    private final BillingCustomers customers;

    private static final String ELIGIBLE = "FROM appointments a WHERE a.business_id = ? "
            + "AND a.booking_source = 'web_marketplace' AND a.status = 'COMPLETED' "
            + "AND a.appointment_date >= ? AND a.appointment_date < ? "
            + "AND a.client_id IS NOT NULL AND a.price IS NOT NULL AND a.price > 0 "
            // The marketplace brought this client: nothing earlier (and not cancelled) exists for them here.
            + "AND NOT EXISTS (SELECT 1 FROM appointments e WHERE e.business_id = a.business_id "
            + "  AND e.client_id = a.client_id AND e.id <> a.id AND e.status <> 'CANCELLED' "
            + "  AND (e.appointment_date < a.appointment_date OR (e.appointment_date = a.appointment_date "
            + "       AND (e.start_time < a.start_time OR (e.start_time = a.start_time AND e.id < a.id))))) "
            + "AND NOT EXISTS (SELECT 1 FROM commission_statement_lines l WHERE l.appointment_id = a.id)";

    /** Result of one run, for logs and tests. */
    public record RunResult(int statementsCreated, int invoiced) {}

    /** Creates the month's statements (once) and bills every statement still waiting to be billed. */
    public RunResult runForMonth(YearMonth month) {
        LocalDate from = month.atDay(1);
        LocalDate to = month.plusMonths(1).atDay(1);
        List<Long> businesses = jdbc.queryForList(
                "SELECT DISTINCT a.business_id FROM appointments a WHERE a.booking_source = 'web_marketplace' "
                + "AND a.status = 'COMPLETED' AND a.appointment_date >= ? AND a.appointment_date < ?",
                Long.class, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        int created = 0;
        for (Long businessId : businesses) {
            try {
                if (Boolean.TRUE.equals(tx.execute(s -> createStatement(businessId, from, to)))) created++;
            } catch (RuntimeException e) {
                log.error("Commission statement for business {} {} failed: {}", businessId, month, e.toString());
            }
        }
        return new RunResult(created, billPending());
    }

    /** @return true when a new statement was written */
    private boolean createStatement(long businessId, LocalDate from, LocalDate to) {
        Integer existing = jdbc.queryForObject(
                "SELECT COUNT(*) FROM commission_statements WHERE business_id = ? AND period = ?",
                Integer.class, businessId, java.sql.Date.valueOf(from));
        if (existing != null && existing > 0) return false;
        Map<String, Object> biz = jdbc.queryForMap("SELECT country_code, currency FROM businesses WHERE id = ?", businessId);
        String country = (String) biz.get("country_code");
        BigDecimal pct = pricing.commissionPct(country);
        if (pct.signum() <= 0) return false;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT a.id, a.appointment_date, a.price " + ELIGIBLE + " ORDER BY a.appointment_date, a.id",
                businessId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        if (rows.isEmpty()) return false;

        BigDecimal base = BigDecimal.ZERO;
        BigDecimal total = BigDecimal.ZERO;
        List<Object[]> lines = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            BigDecimal price = (BigDecimal) r.get("price");
            BigDecimal commission = price.multiply(pct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            base = base.add(price);
            total = total.add(commission);
            lines.add(new Object[] {r.get("id"), r.get("appointment_date"), price, commission});
        }
        if (total.signum() <= 0) return false;
        Long statementId = jdbc.queryForObject(
                "INSERT INTO commission_statements (business_id, period, country_code, pct, bookings_count, base_amount, "
                + "commission_amount, currency) VALUES (?,?,?,?,?,?,?,?) ON CONFLICT (business_id, period) DO NOTHING RETURNING id",
                Long.class, businessId, java.sql.Date.valueOf(from), country, pct, rows.size(), base, total,
                biz.get("currency"));
        if (statementId == null) return false;
        for (Object[] l : lines) {
            jdbc.update("INSERT INTO commission_statement_lines (statement_id, appointment_id, appointment_date, price, commission) "
                    + "VALUES (?,?,?,?,?)", statementId, l[0], l[1], l[2], l[3]);
        }
        return true;
    }

    /** Bills every PENDING statement: an invoice item on the next subscription invoice, or a standalone invoice. */
    public int billPending() {
        if (!provider.enabled()) return 0;
        int done = 0;
        for (Map<String, Object> st : jdbc.queryForList(
                "SELECT id, business_id, period, commission_amount, currency FROM commission_statements "
                + "WHERE status = 'PENDING' ORDER BY period, id")) {
            try {
                bill(st);
                done++;
            } catch (RuntimeException e) {
                log.error("Billing commission statement {} failed (will retry): {}", st.get("id"), e.toString());
            }
        }
        return done;
    }

    private void bill(Map<String, Object> st) {
        long id = ((Number) st.get("id")).longValue();
        long businessId = ((Number) st.get("business_id")).longValue();
        String month = String.valueOf(st.get("period")).substring(0, 7);
        BigDecimal amount = (BigDecimal) st.get("commission_amount");
        String currency = (String) st.get("currency");
        String customerId = customers.ensureCustomer(businessId);
        String description = "booqi marketplace commission " + month;
        Map<String, String> meta = Map.of("statementId", String.valueOf(id), "businessId", String.valueOf(businessId),
                "month", month);

        String itemId = provider.createInvoiceItem(customerId, amount, currency, description, meta,
                "commission-" + businessId + "-" + month);
        boolean onSubscriptionInvoice = hasLiveSubscriptionIn(businessId, currency);
        String mode = "ITEM";
        String ref = itemId;
        if (!onSubscriptionInvoice) {
            ref = provider.createStandaloneInvoice(customerId, currency, 14, meta,
                    "commission-invoice-" + businessId + "-" + month);
            mode = "INVOICE";
        }
        jdbc.update("UPDATE commission_statements SET status = 'INVOICED', invoice_mode = ?, provider_ref = ?, "
                + "invoiced_at = NOW() WHERE id = ? AND status = 'PENDING'", mode, ref, id);
    }

    private boolean hasLiveSubscriptionIn(long businessId, String currency) {
        List<String> cur = jdbc.queryForList(
                "SELECT p.currency FROM business_subscriptions s JOIN billing_plans p ON p.id = s.plan_id "
                + "WHERE s.business_id = ? AND s.stripe_subscription_id IS NOT NULL "
                + "AND s.status IN ('ACTIVE', 'TRIALING', 'PAST_DUE')", String.class, businessId);
        // An item in another currency would not attach to the subscription's invoice.
        return !cur.isEmpty() && currency.equalsIgnoreCase(cur.get(0));
    }

    // ----- reads -----

    /** What a salon would owe so far this month, not yet a statement. */
    public Map<String, Object> accrual(long businessId, YearMonth month) {
        Map<String, Object> biz = jdbc.queryForMap("SELECT country_code, currency FROM businesses WHERE id = ?", businessId);
        BigDecimal pct = pricing.commissionPct((String) biz.get("country_code"));
        LocalDate from = month.atDay(1);
        LocalDate to = month.plusMonths(1).atDay(1);
        List<BigDecimal> prices = jdbc.queryForList("SELECT a.price " + ELIGIBLE, BigDecimal.class,
                businessId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        BigDecimal base = prices.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal total = prices.stream()
                .map(p -> p.multiply(pct).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("month", month.toString());
        m.put("pct", pct);
        m.put("bookings", prices.size());
        m.put("base", base);
        m.put("commission", total);
        m.put("currency", biz.get("currency"));
        return m;
    }

    public List<Map<String, Object>> statements(long businessId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT public_id, period, pct, bookings_count, base_amount, commission_amount, currency, status, "
                + "invoice_mode, invoiced_at FROM commission_statements WHERE business_id = ? ORDER BY period DESC LIMIT 36",
                businessId)) {
            out.add(statementView(r));
        }
        return out;
    }

    /** One month's statement with its lines, scoped to the salon. */
    public Map<String, Object> statement(long businessId, YearMonth month) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, public_id, period, pct, bookings_count, base_amount, commission_amount, currency, status, "
                + "invoice_mode, invoiced_at FROM commission_statements WHERE business_id = ? AND period = ?",
                businessId, java.sql.Date.valueOf(month.atDay(1)));
        if (rows.isEmpty()) return null;
        Map<String, Object> view = statementView(rows.get(0));
        List<Map<String, Object>> lines = new ArrayList<>();
        for (Map<String, Object> l : jdbc.queryForList(
                "SELECT appointment_date, price, commission FROM commission_statement_lines WHERE statement_id = ? "
                + "ORDER BY appointment_date, id", rows.get(0).get("id"))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", String.valueOf(l.get("appointment_date")));
            m.put("price", l.get("price"));
            m.put("commission", l.get("commission"));
            lines.add(m);
        }
        view.put("lines", lines);
        return view;
    }

    private static Map<String, Object> statementView(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("public_id")));
        m.put("month", String.valueOf(r.get("period")).substring(0, 7));
        m.put("pct", r.get("pct"));
        m.put("bookings", r.get("bookings_count"));
        m.put("base", r.get("base_amount"));
        m.put("commission", r.get("commission_amount"));
        m.put("currency", r.get("currency"));
        m.put("status", r.get("status"));
        m.put("invoiceMode", r.get("invoice_mode"));
        m.put("invoicedAt", r.get("invoiced_at") == null ? null : r.get("invoiced_at").toString());
        return m;
    }
}

package com.booksy.business.records;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * What the salon spends.
 *
 * <p>Revenue was tracked in four places and cost in none, so nothing in this system could
 * answer whether a salon made money — which is the only question its owner is actually
 * asking. Takings are not profit, and a busy month with a rent rise in it can be a worse
 * month than a quiet one.
 */
@Service
public class ExpenseService {

    private final JdbcTemplate jdbc;

    public ExpenseService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> list(long businessId, LocalDate from, LocalDate to, String category) {
        return jdbc.queryForList(
                "SELECT e.id, e.category, e.description, e.amount, e.tax_amount, e.spent_on, "
                + "e.payment_method, e.recurs_monthly, e.receipt_url, e.note, s.name AS supplier_name "
                + "FROM expenses e LEFT JOIN suppliers s ON s.id = e.supplier_id "
                + "WHERE e.business_id = ? AND e.spent_on BETWEEN ? AND ? "
                + "AND (?::varchar IS NULL OR e.category = ?::varchar) "
                + "ORDER BY e.spent_on DESC, e.id DESC LIMIT 500",
                businessId, from, to, category, category);
    }

    @Transactional
    public Map<String, Object> add(long businessId, Map<String, Object> body) {
        BigDecimal amount = decimal(body.get("amount"));
        if (amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An expense needs an amount");
        }
        Long id = jdbc.queryForObject(
                "INSERT INTO expenses (business_id, supplier_id, category, description, amount, tax_amount, "
                + "spent_on, payment_method, recurs_monthly, receipt_url, note, created_by) "
                + "VALUES (?,?,COALESCE(?, 'OTHER'),?,?,?,COALESCE(?::date, CURRENT_DATE),?,COALESCE(?, FALSE),?,?,?) "
                + "RETURNING id",
                Long.class, businessId, body.get("supplierId"), body.get("category"), body.get("description"),
                amount, decimal(body.get("taxAmount")), body.get("spentOn"), body.get("paymentMethod"),
                body.get("recursMonthly"), body.get("receiptUrl"), body.get("note"), body.get("createdBy"));
        return jdbc.queryForMap("SELECT * FROM expenses WHERE id = ?", id);
    }

    /** HUB-V3: change an expense of this salon; fields left out keep their value. */
    @Transactional
    public Map<String, Object> update(long businessId, long expenseId, Map<String, Object> body) {
        BigDecimal amount = body.containsKey("amount") ? decimal(body.get("amount")) : null;
        if (amount != null && amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An expense needs an amount");
        }
        int rows = jdbc.update(
                "UPDATE expenses SET category = COALESCE(?, category), description = CASE WHEN ? THEN ? ELSE description END, "
                + "amount = COALESCE(?, amount), spent_on = COALESCE(?::date, spent_on), "
                + "recurs_monthly = COALESCE(?, recurs_monthly), note = CASE WHEN ? THEN ? ELSE note END "
                + "WHERE id = ? AND business_id = ?",
                body.get("category"), body.containsKey("description"), body.get("description"),
                amount, body.get("spentOn"), body.get("recursMonthly"), body.containsKey("note"), body.get("note"),
                expenseId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such expense");
        }
        return jdbc.queryForMap("SELECT * FROM expenses WHERE id = ? AND business_id = ?", expenseId, businessId);
    }

    @Transactional
    public void delete(long businessId, long expenseId) {
        int rows = jdbc.update("DELETE FROM expenses WHERE id = ? AND business_id = ?", expenseId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such expense");
        }
    }

    /**
     * Did this salon make money.
     *
     * <p>Takings come from completed sales, cost from expenses plus what payroll actually
     * approved. Wages entered by hand as an expense are excluded when a payroll run covers
     * the same period, because counting both is the easiest way to make this number a lie.
     */
    public Map<String, Object> profitAndLoss(long businessId, LocalDate from, LocalDate to) {
        Map<String, Object> out = new LinkedHashMap<>();

        // FG-W1-08 AC1: revenue must equal the till. A sale refunded later leaves 'COMPLETED' for
        // 'REFUNDED', so counting only COMPLETED takings while subtracting every refund took the
        // same money off twice (staging: 20 taken, P&L said -10). Takings are every sale that
        // was actually rung up; refunds are those of such sales (a cancelled sale nets to 0).
        BigDecimal takings = nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(total), 0) FROM salon_sales "
                + "WHERE business_id = ? AND sale_date BETWEEN ? AND ? "
                + "AND status IN ('COMPLETED', 'REFUNDED', 'PARTIALLY_REFUNDED')",
                BigDecimal.class, businessId, from, to));

        BigDecimal refunds = nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(r.amount), 0) FROM refunds r JOIN salon_sales s ON s.id = r.sale_id "
                + "WHERE r.business_id = ? AND r.created_at::date BETWEEN ? AND ? AND r.status = 'COMPLETED' "
                + "AND s.status IN ('COMPLETED', 'REFUNDED', 'PARTIALLY_REFUNDED')",
                BigDecimal.class, businessId, from, to));

        BigDecimal wagesFromPayroll = nz(jdbc.queryForObject(
                // Advances were cash out before payday; the wage cost of the run is what was earned.
                "SELECT COALESCE(SUM(total_amount + (SELECT COALESCE(SUM(l.advances), 0) FROM payroll_lines l WHERE l.run_id = payroll_runs.id)), 0) FROM payroll_runs "
                + "WHERE business_id = ? AND status IN ('APPROVED','PAID') "
                + "AND period_start >= ? AND period_end <= ?",
                BigDecimal.class, businessId, from, to));

        // Hand-entered wages are ignored for the period payroll already covers.
        BigDecimal otherCosts = nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM expenses WHERE business_id = ? AND spent_on BETWEEN ? AND ? "
                + "AND (category <> 'WAGES' OR ? = 0) "
                // The expense a paid pay run wrote is already in the run's wages above.
                + "AND id NOT IN (SELECT expense_id FROM payroll_runs WHERE business_id = ? AND expense_id IS NOT NULL)",
                BigDecimal.class, businessId, from, to, wagesFromPayroll.signum(), businessId));

        BigDecimal revenue = takings.subtract(refunds);
        BigDecimal costs = otherCosts.add(wagesFromPayroll);

        // FG-W5-02: what chair renters took, net of their refunds. Not in the salon's revenue.
        out.put("renterRevenue", nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(total), 0) FROM renter_sales "
                + "WHERE business_id = ? AND sale_date BETWEEN ? AND ? "
                + "AND status IN ('COMPLETED', 'REFUNDED', 'PARTIALLY_REFUNDED')",
                BigDecimal.class, businessId, from, to)).subtract(nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(r.amount), 0) FROM refunds r JOIN renter_sales s ON s.id = r.sale_id "
                + "WHERE r.business_id = ? AND r.created_at::date BETWEEN ? AND ? AND r.status = 'COMPLETED' "
                + "AND s.status IN ('COMPLETED', 'REFUNDED', 'PARTIALLY_REFUNDED')",
                BigDecimal.class, businessId, from, to))));
        out.put("revenue", revenue);
        out.put("takings", takings);
        out.put("refunds", refunds);
        out.put("wages", wagesFromPayroll);
        out.put("otherCosts", otherCosts);
        out.put("costs", costs);
        out.put("profit", revenue.subtract(costs));

        out.put("byCategory", jdbc.queryForList(
                "SELECT category, COALESCE(SUM(amount), 0) AS amount, COUNT(*) AS entries "
                + "FROM expenses WHERE business_id = ? AND spent_on BETWEEN ? AND ? "
                + "GROUP BY category ORDER BY amount DESC", businessId, from, to));

        return out;
    }

    /**
     * HUB-V3 profit page: {@link #profitAndLoss} month by month for the last {@code months}
     * months up to {@code end}, with the marketplace commission booqi charges for each month
     * (from salon billing's commission statements, when that table exists) taken off too.
     * Each month is its own date-bounded set of the same queries, so revenue counts once.
     */
    public Map<String, Object> monthly(long businessId, LocalDate end, int months) {
        int n = Math.max(1, Math.min(months, 24));
        LocalDate last = end.withDayOfMonth(1);
        boolean hasCommission = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT to_regclass('public.commission_statements') IS NOT NULL", Boolean.class));
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        BigDecimal[] sum = {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
        for (int i = n - 1; i >= 0; i--) {
            LocalDate from = last.minusMonths(i);
            LocalDate to = from.plusMonths(1).minusDays(1);
            if (to.isAfter(end)) to = end;
            Map<String, Object> pl = profitAndLoss(businessId, from, to);
            BigDecimal commission = hasCommission
                    ? nz(jdbc.queryForObject("SELECT COALESCE(SUM(commission_amount), 0) FROM commission_statements "
                            + "WHERE business_id = ? AND period = ?", BigDecimal.class, businessId, from))
                    : BigDecimal.ZERO;
            BigDecimal revenue = (BigDecimal) pl.get("revenue");
            BigDecimal costs = (BigDecimal) pl.get("costs");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("month", from.toString().substring(0, 7));
            r.put("takings", pl.get("takings"));
            r.put("refunds", pl.get("refunds"));
            r.put("revenue", revenue);
            r.put("renterRevenue", pl.get("renterRevenue"));
            r.put("wages", pl.get("wages"));
            r.put("expenses", pl.get("otherCosts"));
            r.put("commission", commission);
            r.put("profit", revenue.subtract(costs).subtract(commission));
            rows.add(r);
            sum[0] = sum[0].add(revenue);
            sum[1] = sum[1].add((BigDecimal) pl.get("otherCosts"));
            sum[2] = sum[2].add((BigDecimal) pl.get("wages"));
            sum[3] = sum[3].add(commission);
            sum[4] = sum[4].add((BigDecimal) pl.get("refunds"));
        }
        LocalDate first = last.minusMonths(n - 1);
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("revenue", sum[0]);
        totals.put("renterRevenue", rows.stream().map(x -> (BigDecimal) x.get("renterRevenue")).reduce(BigDecimal.ZERO, BigDecimal::add));
        totals.put("refunds", sum[4]);
        totals.put("expenses", sum[1]);
        totals.put("wages", sum[2]);
        totals.put("commission", sum[3]);
        totals.put("profit", sum[0].subtract(sum[1]).subtract(sum[2]).subtract(sum[3]));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("months", rows);
        out.put("totals", totals);
        out.put("byCategory", jdbc.queryForList(
                "SELECT category, COALESCE(SUM(amount), 0) AS amount, COUNT(*) AS entries "
                + "FROM expenses WHERE business_id = ? AND spent_on BETWEEN ? AND ? "
                + "GROUP BY category ORDER BY amount DESC", businessId, first, end));
        out.put("commissionTracked", hasCommission);
        return out;
    }

    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal d) return d;
        if (value instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        if (value instanceof String str && !str.isBlank()) {
            try {
                return new BigDecimal(str.trim());
            } catch (NumberFormatException e) {
                return BigDecimal.ZERO;
            }
        }
        return BigDecimal.ZERO;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}

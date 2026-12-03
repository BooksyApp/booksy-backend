package com.booksy.staff.rota;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.ExpenseApi;

/**
 * What to actually pay people.
 *
 * <p>Commission per staff member has been calculated since the till was built and never
 * turned into a number anybody could act on. Hours were not recorded at all. Tips
 * belonged to the salon. So payroll happened in a spreadsheet, from three sources, none
 * of which agreed.
 *
 * <p>A run is a draft until it is approved. Building it again while it is a draft picks
 * up a late sale; once it is approved the lines are frozen, because a payslip that
 * changes after it has been handed over is not a payslip.
 */
@Service
public class PayrollService {

    private final JdbcTemplate jdbc;
    private final TimesheetService timesheets;
    private final ExpenseApi expenses;

    private static final java.util.Set<String> PAY_METHODS = java.util.Set.of("CASH", "CARD", "TRANSFER");

    public PayrollService(JdbcTemplate jdbc, TimesheetService timesheets, ExpenseApi expenses) {
        this.jdbc = jdbc;
        this.timesheets = timesheets;
        this.expenses = expenses;
    }

    public List<Map<String, Object>> list(long businessId) {
        return jdbc.queryForList(
                "SELECT id, period_start, period_end, status, total_amount, approved_at "
                + "FROM payroll_runs WHERE business_id = ? ORDER BY period_start DESC LIMIT 60", businessId);
    }

    public Map<String, Object> get(long businessId, long runId) {
        Map<String, Object> run;
        try {
            run = jdbc.queryForMap("SELECT * FROM payroll_runs WHERE id = ? AND business_id = ?", runId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such payroll run");
        }
        run.put("lines", jdbc.queryForList(
                "SELECT l.*, s.name AS staff_name FROM payroll_lines l LEFT JOIN staff s ON s.id = l.staff_id "
                + "WHERE l.run_id = ? ORDER BY s.name", runId));
        return run;
    }

    /**
     * Build (or rebuild) a period.
     *
     * <p>Each component stays on its own column: hours times rate, commission on the work
     * they did, the tips they are owed. "Why is my pay this number" is the question
     * payroll exists to answer, and a single total cannot answer it.
     */
    @Transactional
    public Map<String, Object> build(long businessId, LocalDate from, LocalDate to) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, status FROM payroll_runs WHERE business_id = ? AND period_start = ? AND period_end = ?",
                businessId, from, to);
        Long runId = null;
        if (!existing.isEmpty()) {
            if (!"DRAFT".equals(String.valueOf(existing.get(0).get("status")))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "That period is already approved. Approved pay does not get rebuilt.");
            }
            runId = ((Number) existing.get(0).get("id")).longValue();
            jdbc.update("DELETE FROM payroll_lines WHERE run_id = ?", runId);
        } else {
            runId = jdbc.queryForObject(
                    "INSERT INTO payroll_runs (business_id, period_start, period_end) VALUES (?,?,?) RETURNING id",
                    Long.class, businessId, from, to);
        }

        Map<Long, Integer> minutes = timesheets.minutesByStaff(businessId, from, to);
        BigDecimal total = BigDecimal.ZERO;

        for (Map<String, Object> person : jdbc.queryForList(
                "SELECT id, name, hourly_rate, monthly_wage FROM staff WHERE business_id = ?", businessId)) {
            long staffId = ((Number) person.get("id")).longValue();
            int workedMinutes = minutes.getOrDefault(staffId, 0);
            BigDecimal hours = TimesheetService.hoursOf(workedMinutes);

            BigDecimal rate = decimal(person.get("hourly_rate"));
            BigDecimal wage = decimal(person.get("monthly_wage"));
            // Salaried people are paid the wage whatever the hours say; hourly people are
            // paid the hours. A person with neither is commission-only, which is common.
            BigDecimal base = wage.signum() > 0
                    ? wage
                    : hours.multiply(rate).setScale(2, RoundingMode.HALF_UP);

            BigDecimal commission = nz(jdbc.queryForObject(
                    "SELECT COALESCE(SUM(commission_amount), 0) FROM commissions "
                    + "WHERE business_id = ? AND staff_id = ? AND status <> 'CANCELLED' "
                    + "AND commission_date BETWEEN ? AND ?",
                    BigDecimal.class, businessId, staffId, from, to));

            // Only what is still owed: a cash tip left the drawer into their hand on the
            // day, and paying it again at the end of the month pays it twice.
            BigDecimal tips = nz(jdbc.queryForObject(
                    "SELECT COALESCE(SUM(amount), 0) FROM sale_tips "
                    + "WHERE business_id = ? AND staff_id = ? AND NOT paid_out "
                    + "AND created_at::date BETWEEN ? AND ?",
                    BigDecimal.class, businessId, staffId, from, to));

            BigDecimal gross = base.add(commission).add(tips);
            // Advances already handed over come off, but never below zero: what is left
            // over stays outstanding and comes off the next run.
            BigDecimal advances = gross.signum() > 0
                    ? outstandingAdvances(businessId, staffId, to).min(gross) : BigDecimal.ZERO;
            BigDecimal lineTotal = gross.subtract(advances);
            if (gross.signum() == 0 && workedMinutes == 0) {
                // Nobody wants a payslip for zero. A person who did not work this period
                // is absent from the run rather than present at nothing.
                continue;
            }

            jdbc.update(
                    "INSERT INTO payroll_lines (run_id, staff_id, hours, base_pay, commission, tips, advances, total) "
                    + "VALUES (?,?,?,?,?,?,?,?)",
                    runId, staffId, hours, base, commission, tips, advances, lineTotal);
            total = total.add(lineTotal);
        }

        jdbc.update("UPDATE payroll_runs SET total_amount = ? WHERE id = ?", total, runId);
        return get(businessId, runId);
    }

    /** A manager's adjustment on one line — a bonus, a deduction, a correction. */
    @Transactional
    public Map<String, Object> adjust(long businessId, long runId, long lineId, BigDecimal amount, String note) {
        assertDraft(businessId, runId);
        int rows = jdbc.update(
                "UPDATE payroll_lines SET adjustment = ?, note = ?, "
                + "total = base_pay + commission + tips - advances + ? WHERE id = ? AND run_id = ?",
                amount, note, amount, lineId, runId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such payroll line");
        }
        jdbc.update("UPDATE payroll_runs SET total_amount = "
                + "(SELECT COALESCE(SUM(total), 0) FROM payroll_lines WHERE run_id = ?) WHERE id = ?", runId, runId);
        return get(businessId, runId);
    }

    /**
     * Throws a draft away (hard delete, lines included). Only a DRAFT: approved and paid runs are
     * payslips and stay. A draft holds nothing — advances are only settled (repaid) on approval,
     * and tips and commission are only marked paid then — so deleting one leaves every advance
     * outstanding and available to the next run, with nothing to release.
     */
    @Transactional
    public void deleteDraft(long businessId, long runId) {
        Map<String, Object> run = get(businessId, runId);
        if (!"DRAFT".equals(String.valueOf(run.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Yalnız qaralama silinə bilər");
        }
        jdbc.update("DELETE FROM payroll_lines WHERE run_id = ?", runId);
        int rows = jdbc.update("DELETE FROM payroll_runs WHERE id = ? AND business_id = ? AND status = 'DRAFT'",
                runId, businessId);
        if (rows == 0) {
            // Approved between the read and the delete.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Yalnız qaralama silinə bilər");
        }
    }

    /**
     * Sign it off. Settles the tips it counted in the same transaction, so the same money
     * cannot be paid again by the tips screen next week.
     */
    @Transactional
    public Map<String, Object> approve(long businessId, long runId, Long approverId) {
        Map<String, Object> run = assertDraft(businessId, runId);
        Object from = run.get("period_start");
        Object to = run.get("period_end");

        jdbc.update("UPDATE sale_tips SET paid_out = TRUE, paid_out_at = NOW() "
                + "WHERE business_id = ? AND NOT paid_out AND created_at::date BETWEEN ?::date AND ?::date",
                businessId, from, to);

        // Commission settled by this run must not be counted again by the next one.
        jdbc.update("UPDATE commissions SET status = 'PAID', updated_at = NOW() "
                + "WHERE business_id = ? AND status = 'PENDING' AND commission_date BETWEEN ?::date AND ?::date",
                businessId, from, to);

        // Advances taken off in this run are settled now, oldest first.
        for (Map<String, Object> l : jdbc.queryForList(
                "SELECT staff_id, advances FROM payroll_lines WHERE run_id = ? AND advances > 0", runId)) {
            settleAdvances(businessId, ((Number) l.get("staff_id")).longValue(), decimal(l.get("advances")),
                    java.sql.Date.valueOf(String.valueOf(to)).toLocalDate());
        }

        jdbc.update("UPDATE payroll_runs SET status = 'APPROVED', approved_by = ?, approved_at = NOW() WHERE id = ?",
                approverId, runId);
        return get(businessId, runId);
    }

    /**
     * The owner has paid the run. Writes what was paid (the run total, after advances) as a WAGES
     * expense through the business ExpenseApi; the profit and loss does not count that expense a
     * second time (it already takes the run's wages by period).
     */
    @Transactional
    public Map<String, Object> markPaid(long businessId, long runId, LocalDate paidOn, String method) {
        String how = method == null || method.isBlank() ? "CASH" : method.trim().toUpperCase();
        if (!PAY_METHODS.contains(how)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "method must be CASH, CARD or TRANSFER");
        }
        Map<String, Object> run = get(businessId, runId);
        if (!"APPROVED".equals(String.valueOf(run.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Approve the run before marking it paid");
        }
        LocalDate day = paidOn != null ? paidOn : LocalDate.now(java.time.ZoneId.of("Asia/Baku"));
        BigDecimal total = decimal(run.get("total_amount"));
        Long expenseId = null;
        if (total.signum() > 0) {
            expenseId = expenses.record(businessId, new ExpenseApi.ExpenseEntry("WAGES",
                    "Maaş: " + run.get("period_start") + " — " + run.get("period_end"), total, day, how));
        }
        int rows = jdbc.update(
                "UPDATE payroll_runs SET status = 'PAID', paid_at = ?, paid_method = ?, expense_id = ? "
                + "WHERE id = ? AND business_id = ? AND status = 'APPROVED'",
                day, how, expenseId, runId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Approve the run before marking it paid");
        }
        return get(businessId, runId);
    }

    // ----------------------------------------------------------------- advances

    /** Advances given to staff, newest first, with what is still outstanding on each. */
    public List<Map<String, Object>> advances(long businessId, Long staffId) {
        return jdbc.queryForList(
                "SELECT a.id, a.staff_id, s.name AS staff_name, a.amount, a.repaid, a.amount - a.repaid AS outstanding, "
                + "a.given_on, a.note FROM staff_advances a JOIN staff s ON s.id = a.staff_id "
                + "WHERE a.business_id = ? AND (?::bigint IS NULL OR a.staff_id = ?::bigint) "
                + "ORDER BY a.given_on DESC, a.id DESC LIMIT 200", businessId, staffId, staffId);
    }

    @Transactional
    public Map<String, Object> addAdvance(long businessId, long staffId, BigDecimal amount, LocalDate givenOn, String note) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be more than 0");
        }
        Integer own = jdbc.queryForObject(
                "SELECT COUNT(*) FROM staff WHERE id = ? AND business_id = ?", Integer.class, staffId, businessId);
        if (own == null || own == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such staff member");
        }
        long id = jdbc.queryForObject(
                "INSERT INTO staff_advances (business_id, staff_id, amount, given_on, note) VALUES (?,?,?,?,?) RETURNING id",
                Long.class, businessId, staffId, amount, givenOn != null ? givenOn : LocalDate.now(java.time.ZoneId.of("Asia/Baku")),
                note == null || note.isBlank() ? null : note.trim());
        return advances(businessId, staffId).stream().filter(a -> ((Number) a.get("id")).longValue() == id)
                .findFirst().orElseThrow();
    }

    /** An advance nobody has taken anything off yet can be deleted (entered by mistake). */
    @Transactional
    public void deleteAdvance(long businessId, long advanceId) {
        int rows = jdbc.update(
                "DELETE FROM staff_advances WHERE id = ? AND business_id = ? AND repaid = 0", advanceId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No such advance, or part of it is already settled");
        }
    }

    private BigDecimal outstandingAdvances(long businessId, long staffId, LocalDate upTo) {
        return nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount - repaid), 0) FROM staff_advances "
                + "WHERE business_id = ? AND staff_id = ? AND given_on <= ?",
                BigDecimal.class, businessId, staffId, upTo));
    }

    private void settleAdvances(long businessId, long staffId, BigDecimal amount, LocalDate upTo) {
        BigDecimal left = amount;
        List<Map<String, Object>> open = new ArrayList<>(jdbc.queryForList(
                "SELECT id, amount - repaid AS open FROM staff_advances "
                + "WHERE business_id = ? AND staff_id = ? AND given_on <= ? AND repaid < amount ORDER BY given_on, id",
                businessId, staffId, upTo));
        for (Map<String, Object> a : open) {
            if (left.signum() <= 0) break;
            BigDecimal take = decimal(a.get("open")).min(left);
            jdbc.update("UPDATE staff_advances SET repaid = repaid + ? WHERE id = ?", take, a.get("id"));
            left = left.subtract(take);
        }
    }

    private Map<String, Object> assertDraft(long businessId, long runId) {
        Map<String, Object> run = get(businessId, runId);
        if (!"DRAFT".equals(String.valueOf(run.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That run is no longer a draft");
        }
        return run;
    }

    private static BigDecimal decimal(Object value) {
        return value instanceof BigDecimal d ? d
                : value instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : BigDecimal.ZERO;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}

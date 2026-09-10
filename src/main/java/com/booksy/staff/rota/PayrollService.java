package com.booksy.staff.rota;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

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

    public PayrollService(JdbcTemplate jdbc, TimesheetService timesheets) {
        this.jdbc = jdbc;
        this.timesheets = timesheets;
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

            BigDecimal lineTotal = base.add(commission).add(tips);
            if (lineTotal.signum() == 0 && workedMinutes == 0) {
                // Nobody wants a payslip for zero. A person who did not work this period
                // is absent from the run rather than present at nothing.
                continue;
            }

            jdbc.update(
                    "INSERT INTO payroll_lines (run_id, staff_id, hours, base_pay, commission, tips, total) "
                    + "VALUES (?,?,?,?,?,?,?)",
                    runId, staffId, hours, base, commission, tips, lineTotal);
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
                + "total = base_pay + commission + tips + ? WHERE id = ? AND run_id = ?",
                amount, note, amount, lineId, runId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such payroll line");
        }
        jdbc.update("UPDATE payroll_runs SET total_amount = "
                + "(SELECT COALESCE(SUM(total), 0) FROM payroll_lines WHERE run_id = ?) WHERE id = ?", runId, runId);
        return get(businessId, runId);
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

        jdbc.update("UPDATE payroll_runs SET status = 'APPROVED', approved_by = ?, approved_at = NOW() WHERE id = ?",
                approverId, runId);
        return get(businessId, runId);
    }

    @Transactional
    public Map<String, Object> markPaid(long businessId, long runId) {
        int rows = jdbc.update(
                "UPDATE payroll_runs SET status = 'PAID' WHERE id = ? AND business_id = ? AND status = 'APPROVED'",
                runId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Approve the run before marking it paid");
        }
        return get(businessId, runId);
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

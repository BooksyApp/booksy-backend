package com.booksy.staff.rent;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.ExpenseApi;

/**
 * FG-W5-02: chair rent. A staff member can be flagged as a renter with a weekly or monthly rent and a due
 * day. The ledger lists each due date with its status (paid, due, overdue). Marking a due date paid writes
 * the rent as a RENT expense. Nothing is charged online.
 *
 * Due dates are worked out from the rental terms, not stored: a due date exists once it has come up
 * (or is the next one). Only paid dates are stored, in chair_rent_payments.
 */
@Service
@RequiredArgsConstructor
public class ChairRentService {

    /** The salon's day for "overdue" (booqi's market zone). */
    static final ZoneId SALON_ZONE = ZoneId.of("Asia/Baku");
    static final Set<String> PERIODS = Set.of("WEEKLY", "MONTHLY");
    static final Set<String> METHODS = Set.of("CASH", "CARD", "TRANSFER");
    static final int MAX_ROWS = 24;

    private final JdbcTemplate jdbc;
    private final ExpenseApi expenses;

    public record Rental(String period, BigDecimal amount, int dueDay, LocalDate startsOn, boolean active) {}

    /** renter false stops the rent (history is kept). Terms are required when renter is true. */
    public record RentalRequest(Boolean renter, String period, BigDecimal amount, Integer dueDay, LocalDate startsOn) {}

    public record PaymentRequest(LocalDate dueOn, LocalDate paidOn, String method) {}

    public record LedgerRow(LocalDate dueOn, BigDecimal amount, String status, LocalDate paidOn, String method) {}

    public record Ledger(Rental rental, int overdueCount, List<LedgerRow> rows) {}

    public Ledger get(long businessId, long staffId) {
        requireStaff(businessId, staffId);
        return ledger(businessId, staffId, LocalDate.now(SALON_ZONE));
    }

    @Transactional
    public Ledger save(long businessId, long staffId, RentalRequest req) {
        requireStaff(businessId, staffId);
        Rental existing = findRental(businessId, staffId);
        if (req == null || req.renter() == null) throw bad("renter is required");
        if (!req.renter()) {
            if (existing != null) {
                jdbc.update("UPDATE chair_rentals SET active = FALSE, ended_on = ? WHERE business_id = ? AND staff_id = ?",
                        LocalDate.now(SALON_ZONE), businessId, staffId);
            }
            return ledger(businessId, staffId, LocalDate.now(SALON_ZONE));
        }
        String period = req.period() == null ? null : req.period().toUpperCase();
        if (period == null || !PERIODS.contains(period)) throw bad("period must be WEEKLY or MONTHLY");
        if (req.amount() == null || req.amount().signum() <= 0) throw bad("amount must be more than 0");
        if (req.dueDay() == null) throw bad("dueDay is required");
        int maxDay = "WEEKLY".equals(period) ? 7 : 28;
        if (req.dueDay() < 1 || req.dueDay() > maxDay) {
            throw bad("dueDay must be 1 to " + maxDay + (period.equals("WEEKLY") ? " (ISO weekday)" : " (day of month)"));
        }
        LocalDate startsOn = req.startsOn() != null ? req.startsOn()
                : existing != null ? existing.startsOn() : LocalDate.now(SALON_ZONE);
        jdbc.update(
                "INSERT INTO chair_rentals (business_id, staff_id, period, amount, due_day, starts_on, active) "
                + "VALUES (?, ?, ?, ?, ?, ?, TRUE) "
                + "ON CONFLICT (staff_id) DO UPDATE SET period = EXCLUDED.period, amount = EXCLUDED.amount, "
                + "due_day = EXCLUDED.due_day, starts_on = EXCLUDED.starts_on, active = TRUE, ended_on = NULL",
                businessId, staffId, period, req.amount(), req.dueDay(), startsOn);
        return ledger(businessId, staffId, LocalDate.now(SALON_ZONE));
    }

    /** Marks one due date paid and writes the rent as a RENT expense. A due date can be paid once. */
    @Transactional
    public Ledger markPaid(long businessId, long staffId, PaymentRequest req) {
        requireStaff(businessId, staffId);
        if (req == null || req.dueOn() == null) throw bad("dueOn is required");
        String method = req.method() == null ? null : req.method().toUpperCase();
        if (method == null || !METHODS.contains(method)) throw bad("method must be CASH, CARD or TRANSFER");
        LocalDate today = LocalDate.now(SALON_ZONE);
        Rental rental = findRental(businessId, staffId);
        if (rental == null || !rental.active()) throw bad("This staff member does not rent a chair");
        if (!dueDates(rental, today).contains(req.dueOn())) throw bad("That is not a due date of this rent");
        if (paidOn(businessId, staffId, req.dueOn()) != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That rent is already paid");
        }
        LocalDate paidOn = req.paidOn() != null ? req.paidOn() : today;
        String name = jdbc.queryForObject("SELECT name FROM staff WHERE id = ? AND business_id = ?", String.class,
                staffId, businessId);
        long expenseId = expenses.record(businessId, new ExpenseApi.ExpenseEntry("RENT",
                "Kreslo icarəsi: " + name + " (" + req.dueOn() + ")", rental.amount(), paidOn, method));
        try {
            jdbc.update(
                    "INSERT INTO chair_rent_payments (rental_id, due_on, paid_on, method, amount, expense_id) "
                    + "SELECT id, ?, ?, ?, amount, ? FROM chair_rentals WHERE business_id = ? AND staff_id = ?",
                    req.dueOn(), paidOn, method, expenseId, businessId, staffId);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That rent is already paid");
        }
        return ledger(businessId, staffId, today);
    }

    private Ledger ledger(long businessId, long staffId, LocalDate today) {
        Rental rental = findRental(businessId, staffId);
        Map<LocalDate, LedgerRow> paid = new HashMap<>();
        for (LedgerRow p : paymentRows(businessId, staffId)) paid.put(p.dueOn(), p);
        List<LedgerRow> rows = new ArrayList<>();
        if (rental != null && rental.active()) {
            for (LocalDate due : dueDates(rental, today)) {
                LedgerRow p = paid.get(due);
                if (p != null) {
                    rows.add(p);
                } else {
                    String status = due.isBefore(today) ? "OVERDUE" : "DUE";
                    rows.add(new LedgerRow(due, rental.amount(), status, null, null));
                }
            }
        } else {
            rows.addAll(paid.values());
            rows.sort((a, b) -> b.dueOn().compareTo(a.dueOn()));
        }
        int overdue = (int) rows.stream().filter(r -> "OVERDUE".equals(r.status())).count();
        return new Ledger(rental, overdue, rows);
    }

    /**
     * Every due date from the start up to today, plus the next one, newest last, at most MAX_ROWS. Pure, so
     * the tests can check it without a database.
     */
    static List<LocalDate> dueDates(Rental r, LocalDate today) {
        List<LocalDate> out = new ArrayList<>();
        if ("WEEKLY".equals(r.period())) {
            LocalDate d = r.startsOn().plusDays((r.dueDay() - r.startsOn().getDayOfWeek().getValue() + 7) % 7);
            while (true) {
                out.add(d);
                if (d.isAfter(today)) break;
                d = d.plusWeeks(1);
            }
        } else {
            YearMonth m = YearMonth.from(r.startsOn());
            while (true) {
                LocalDate d = m.atDay(Math.min(r.dueDay(), m.lengthOfMonth()));
                if (!d.isBefore(r.startsOn())) {
                    out.add(d);
                    if (d.isAfter(today)) break;
                }
                m = m.plusMonths(1);
            }
        }
        return out.size() > MAX_ROWS ? out.subList(out.size() - MAX_ROWS, out.size()) : out;
    }

    private Rental findRental(long businessId, long staffId) {
        List<Rental> rows = jdbc.query(
                "SELECT period, amount, due_day, starts_on, active FROM chair_rentals "
                + "WHERE business_id = ? AND staff_id = ?",
                (rs, n) -> new Rental(rs.getString(1), rs.getBigDecimal(2), rs.getInt(3),
                        rs.getObject(4, LocalDate.class), rs.getBoolean(5)),
                businessId, staffId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<LedgerRow> paymentRows(long businessId, long staffId) {
        return jdbc.query(
                "SELECT p.due_on, p.amount, p.paid_on, p.method FROM chair_rent_payments p "
                + "JOIN chair_rentals r ON r.id = p.rental_id WHERE r.business_id = ? AND r.staff_id = ?",
                (rs, n) -> new LedgerRow(rs.getObject(1, LocalDate.class), rs.getBigDecimal(2), "PAID",
                        rs.getObject(3, LocalDate.class), rs.getString(4)),
                businessId, staffId);
    }

    private LocalDate paidOn(long businessId, long staffId, LocalDate dueOn) {
        List<LocalDate> rows = jdbc.query(
                "SELECT p.paid_on FROM chair_rent_payments p JOIN chair_rentals r ON r.id = p.rental_id "
                + "WHERE r.business_id = ? AND r.staff_id = ? AND p.due_on = ?",
                (rs, n) -> rs.getObject(1, LocalDate.class), businessId, staffId, dueOn);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void requireStaff(long businessId, long staffId) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM staff WHERE id = ? AND business_id = ?",
                Integer.class, staffId, businessId);
        if (n == null || n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found");
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

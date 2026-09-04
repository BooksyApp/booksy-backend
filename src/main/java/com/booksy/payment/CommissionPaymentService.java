package com.booksy.payment;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.dto.CommissionPaymentRequest;

/**
 * #17 (salon-hub): {@code commissions.payment_id} has referenced a payments table
 * since V1__baseline.sql, but nothing ever created one — recording that a business
 * paid a staff member (settling their pending commissions) had no backend at all.
 *
 * A payment optionally settles specific {@code commissions} rows: marks them PAID and
 * links {@code payment_id} back to this payment. Cancelling a payment reverses that —
 * the commissions it had settled go back to PENDING with {@code payment_id} cleared,
 * rather than being left permanently PAID against a payment that no longer stands.
 */
@Service
public class CommissionPaymentService {

    private final JdbcTemplate jdbc;

    public CommissionPaymentService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // #17: match CommissionService's fix — a bare SELECT * on a raw Map<String,Object>
    // response ships snake_case column names verbatim; the frontend's Payment interface
    // (and CreatePaymentRequest's mirror image) declare camelCase.
    private static final String PAYMENT_COLUMNS =
        "id, business_id AS \"businessId\", staff_id AS \"staffId\", amount, method, status, "
        + "payment_date AS \"paymentDate\", period_start AS \"periodStart\", period_end AS \"periodEnd\", "
        + "reference_number AS \"referenceNumber\", notes, created_at AS \"createdAt\", updated_at AS \"updatedAt\"";

    @Transactional
    public Map<String, Object> createPayment(CommissionPaymentRequest req) {
        LocalDate paymentDate = req.paymentDate() != null ? req.paymentDate() : LocalDate.now();
        String method = req.method() != null && !req.method().isBlank() ? req.method() : "CASH";

        Long id = jdbc.queryForObject(
            "INSERT INTO commission_payments (business_id, staff_id, amount, method, status, " +
            "payment_date, period_start, period_end, reference_number, notes) " +
            "VALUES (?,?,?,?,'PROCESSED',?,?,?,?,?) RETURNING id",
            Long.class,
            req.businessId(), req.staffId(), req.amount(), method,
            paymentDate, req.periodStart(), req.periodEnd(), req.referenceNumber(), req.notes());

        if (req.commissionIds() != null && !req.commissionIds().isEmpty()) {
            // Scoped to the same business+staff as the payment — a caller can't settle
            // another tenant's (or another staff member's) commissions by id-guessing.
            for (Long commissionId : req.commissionIds()) {
                jdbc.update(
                    "UPDATE commissions SET status = 'PAID', payment_id = ?, updated_at = NOW() " +
                    "WHERE id = ? AND business_id = ? AND staff_id = ? AND status = 'PENDING'",
                    id, commissionId, req.businessId(), req.staffId());
            }
        }

        return getById(id);
    }

    public List<Map<String, Object>> paymentsByStaff(Long businessId, Long staffId) {
        return jdbc.queryForList(
            "SELECT " + PAYMENT_COLUMNS + " FROM commission_payments "
            + "WHERE business_id = ? AND staff_id = ? ORDER BY payment_date DESC, created_at DESC",
            businessId, staffId);
    }

    public List<Map<String, Object>> paymentsByDateRange(Long businessId, Long staffId,
            LocalDate startDate, LocalDate endDate) {
        return jdbc.queryForList(
            "SELECT " + PAYMENT_COLUMNS + " FROM commission_payments "
            + "WHERE business_id = ? AND staff_id = ? AND payment_date BETWEEN ? AND ? "
            + "ORDER BY payment_date DESC, created_at DESC",
            businessId, staffId, startDate, endDate);
    }

    public List<Map<String, Object>> paymentsByBusiness(Long businessId) {
        return jdbc.queryForList(
            "SELECT " + PAYMENT_COLUMNS + " FROM commission_payments "
            + "WHERE business_id = ? ORDER BY payment_date DESC, created_at DESC",
            businessId);
    }

    public Map<String, Object> updateStatus(Long id, String status) {
        int rows = jdbc.update(
            "UPDATE commission_payments SET status = ?, updated_at = NOW() WHERE id = ?",
            status, id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        return getById(id);
    }

    @Transactional
    public Map<String, Object> cancelPayment(Long id) {
        int rows = jdbc.update(
            "UPDATE commission_payments SET status = 'CANCELLED', updated_at = NOW() WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");

        // Reverse the settlement: the commissions this payment had marked PAID go back
        // to PENDING rather than staying permanently settled against a cancelled payment.
        jdbc.update(
            "UPDATE commissions SET status = 'PENDING', payment_id = NULL, updated_at = NOW() " +
            "WHERE payment_id = ?", id);

        return getById(id);
    }

    private Map<String, Object> getById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT " + PAYMENT_COLUMNS + " FROM commission_payments WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found");
        return rows.get(0);
    }
}

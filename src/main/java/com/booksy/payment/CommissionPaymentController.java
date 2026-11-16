package com.booksy.payment;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.payment.dto.CommissionPaymentRequest;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #17 (salon-hub): recording that a business paid a staff member (settling pending
 * commissions) — see {@link CommissionPaymentService}. Mapped at {@code /api/payments}
 * alongside {@code com.booksy.booking.controller.PaymentController} (Stripe checkout/
 * refund/webhook) — the two share a base path but no individual route overlaps.
 */
@RestController
@RequestMapping("/api/payments")
public class CommissionPaymentController {

    private final CommissionPaymentService payments;

    public CommissionPaymentController(CommissionPaymentService payments) {
        this.payments = payments;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createPayment(@Valid @RequestBody CommissionPaymentRequest body) {
        return payments.createPayment(body);
    }

    @GetMapping("/business/{businessId}/staff/{staffId}")
    public List<Map<String, Object>> getPaymentsByStaff(@PathVariable Long businessId,
                                                         @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return payments.paymentsByStaff(businessId, staffId);
    }

    @GetMapping("/business/{businessId}/staff/{staffId}/date-range")
    public List<Map<String, Object>> getPaymentsByDateRange(
            @PathVariable Long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return payments.paymentsByDateRange(businessId, staffId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> getPaymentsByBusiness(@PathVariable Long businessId) {
        return payments.paymentsByBusiness(businessId);
    }

    @PutMapping("/{id}/status")
    public Map<String, Object> updateStatus(@PathVariable @IdOf(PublicIdKind.COMMISSION_PAYMENT) Long id, @RequestParam String status) {
        return payments.updateStatus(id, status);
    }

    @PutMapping("/{id}/cancel")
    public Map<String, Object> cancelPayment(@PathVariable @IdOf(PublicIdKind.COMMISSION_PAYMENT) Long id) {
        return payments.cancelPayment(id);
    }
}

package com.booksy.payment;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.payment.dto.CommissionRuleRequest;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Commission Rules — define what % or flat fee each staff member earns per category.
 * Commissions     — calculated earnings per sale/appointment.
 *
 * Routes:
 *   /api/commission-rules/**  → commission rule CRUD
 *   /api/commissions/**       → calculated commissions per staff
 *
 * #72: all SQL + rule logic lives in {@link CommissionService}; this class is only
 * the HTTP mapping. Rule targeting / value rules are documented there.
 */
@RestController
public class CommissionController {

    private final CommissionService commissions;
    private final com.booksy.booking.api.BookingRefs bookingRefs;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    public CommissionController(CommissionService commissions, com.booksy.booking.api.BookingRefs bookingRefs,
            com.booksy.platform.ids.api.PublicIds publicIds) {
        this.commissions = commissions;
        this.bookingRefs = bookingRefs;
        this.publicIds = publicIds;
    }

    // ── COMMISSION RULES ─────────────────────────────────────────────────────

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION_RULE)
    @GetMapping("/api/commission-rules/business/{businessId}")
    public List<Map<String, Object>> getRulesByBusiness(@PathVariable Long businessId) {
        return commissions.rulesByBusiness(businessId);
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION_RULE)
    @GetMapping("/api/commission-rules/business/{businessId}/category/{category}")
    public List<Map<String, Object>> getRulesByCategory(@PathVariable Long businessId,
                                                        @PathVariable String category) {
        return commissions.rulesByCategory(businessId, category);
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION_RULE)
    @GetMapping("/api/commission-rules/business/{businessId}/staff/{staffId}")
    public List<Map<String, Object>> getRulesByStaff(@PathVariable Long businessId,
                                                     @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return commissions.rulesByStaff(businessId, staffId);
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION_RULE)
    @PostMapping("/api/commission-rules")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createRule(@Valid @RequestBody CommissionRuleRequest body) {
        return commissions.createRule(body);
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION_RULE)
    @PutMapping("/api/commission-rules/{id}")
    public Map<String, Object> updateRule(@PathVariable @IdOf(PublicIdKind.COMMISSION_RULE) Long id, @RequestBody Map<String, Object> body) {
        // staffId/serviceId: number or public UUID; the service checks they belong to the rule's salon.
        return commissions.updateRule(id, PaymentIdsOut.in(publicIds, body,
                Map.of("staffId", PublicIdKind.STAFF, "serviceId", PublicIdKind.SERVICE), null));
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION_RULE)
    @PutMapping("/api/commission-rules/{id}/deactivate")
    public Map<String, Object> deactivateRule(@PathVariable @IdOf(PublicIdKind.COMMISSION_RULE) Long id) {
        return commissions.deactivateRule(id);
    }

    @DeleteMapping("/api/commission-rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRule(@PathVariable @IdOf(PublicIdKind.COMMISSION_RULE) Long id) {
        commissions.deleteRule(id);
    }

    @DeleteMapping("/api/commission-rules/business/{businessId}/all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAllRulesForBusiness(@PathVariable Long businessId) {
        commissions.deleteAllRulesForBusiness(businessId);
    }

    // ── COMMISSIONS ──────────────────────────────────────────────────────────

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION)
    @GetMapping("/api/commissions/business/{businessId}/staff/{staffId}")
    public List<Map<String, Object>> getCommissions(@PathVariable Long businessId,
                                                    @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return commissions.commissions(businessId, staffId);
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION)
    @GetMapping("/api/commissions/business/{businessId}/staff/{staffId}/pending")
    public List<Map<String, Object>> getPendingCommissions(@PathVariable Long businessId,
                                                           @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return commissions.pendingCommissions(businessId, staffId);
    }

    /** FG-W2-10: the caller's own commissions for one day. Any team member may read it: it is their own staff record only. */
    @GetMapping("/api/businesses/{businessId}/my-day/earnings")
    public Map<String, Object> myEarnings(@PathVariable Long businessId,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                          Authentication auth) {
        return commissions.myEarnings(businessId, auth == null ? "" : auth.getName(), date);
    }

    @GetMapping("/api/commissions/business/{businessId}/staff/{staffId}/total-pending")
    public Map<String, Object> getTotalPending(@PathVariable Long businessId,
                                               @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId) {
        return commissions.totalPending(businessId, staffId);
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION)
    @PutMapping("/api/commissions/{id}/cancel")
    public Map<String, Object> cancelCommission(@PathVariable @IdOf(PublicIdKind.COMMISSION) Long id) {
        return commissions.cancelCommission(id);
    }

    @PaymentIdsOut.Out(PublicIdKind.COMMISSION)
    @PutMapping("/api/commissions/appointment/{appointmentId}/cancel")
    public Map<String, Object> cancelCommissionByAppointment(@PathVariable("appointmentId") String appointmentRef) {
        return commissions.cancelCommissionByAppointment(bookingRefs.resolve(appointmentRef));
    }
}

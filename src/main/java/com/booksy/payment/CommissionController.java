package com.booksy.payment;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.*;

/**
 * Commission Rules — define what % or flat fee each staff member earns per category.
 * Commissions     — calculated earnings per sale/appointment.
 *
 * Routes:
 *   /api/commission-rules/**  → commission rule CRUD
 *   /api/commissions/**       → calculated commissions per staff
 *
 * Rule targeting (#180). A rule is scoped by any combination of {@code staff_id},
 * {@code service_id} and {@code category}; NULL means "matches any". When several
 * active rules match a sold line, the most specific wins, scored by
 * {@code CommissionApiImpl.specificity()}:
 *   staff_id match = 4, service_id match = 2, category match = 1
 * so staff+service &gt; staff+category &gt; staff &gt; service &gt; category &gt; the
 * business default (all three NULL / 'DEFAULT').
 *
 * A PERCENTAGE rule's {@code value} is a percent and must be 0–100; a FIXED rule's
 * {@code value} is a currency amount and must be ≥ 0.
 */
@RestController
public class CommissionController {

    private final JdbcTemplate jdbc;

    public CommissionController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }


    // ── COMMISSION RULES ─────────────────────────────────────────────────────

    @GetMapping("/api/commission-rules/business/{businessId}")
    public List<Map<String, Object>> getRulesByBusiness(@PathVariable Long businessId) {
        return jdbc.queryForList(
            "SELECT * FROM commission_rules WHERE business_id = ? AND is_active = true ORDER BY category, staff_id NULLS LAST",
            businessId);
    }

    @GetMapping("/api/commission-rules/business/{businessId}/category/{category}")
    public List<Map<String, Object>> getRulesByCategory(@PathVariable Long businessId,
                                                         @PathVariable String category) {
        return jdbc.queryForList(
            "SELECT * FROM commission_rules WHERE business_id = ? AND category = ? AND is_active = true",
            businessId, category.toUpperCase());
    }

    @GetMapping("/api/commission-rules/business/{businessId}/staff/{staffId}")
    public List<Map<String, Object>> getRulesByStaff(@PathVariable Long businessId,
                                                      @PathVariable Long staffId) {
        return jdbc.queryForList(
            "SELECT * FROM commission_rules WHERE business_id = ? AND (staff_id = ? OR staff_id IS NULL) AND is_active = true ORDER BY staff_id NULLS LAST",
            businessId, staffId);
    }

    @PostMapping("/api/commission-rules")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createRule(@RequestBody Map<String, Object> body) {
        String type = str(body.getOrDefault("type", "PERCENTAGE"));
        BigDecimal value = toDecimal(body.getOrDefault("value", 0));
        validateRuleValue(type, value);   // #180
        Long id = jdbc.queryForObject(
            "INSERT INTO commission_rules (business_id, staff_id, service_id, category, type, value, description, is_active) " +
            "VALUES (?,?,?,?,?,?,?,?) RETURNING id",
            Long.class,
            toLong(body.get("businessId")), toLong(body.get("staffId")),
            toLong(body.get("serviceId")),
            str(body.getOrDefault("category", "DEFAULT")),
            type,
            value,
            body.get("description"),
            body.getOrDefault("isActive", true)
        );
        return getRuleById(id);
    }

    @PutMapping("/api/commission-rules/{id}")
    public Map<String, Object> updateRule(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        // #180: if the value is being changed, validate it against the effective type
        // (the one in the request, or the rule's current type when not being changed).
        if (body.get("value") != null) {
            String effectiveType = body.get("type") != null ? str(body.get("type")) : jdbc.query(
                "SELECT type FROM commission_rules WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, id);
            validateRuleValue(effectiveType, toDecimal(body.get("value")));
        }
        // #176: for staff_id / service_id, "key present with null value" must clear the
        // column (turn a staff- or service-specific rule into a global/default one).
        // COALESCE can't express that, so gate each with a "was the key sent?" boolean.
        jdbc.update(
            "UPDATE commission_rules SET category = COALESCE(?, category), type = COALESCE(?, type), " +
            "value = COALESCE(?, value), description = COALESCE(?, description), " +
            "is_active = COALESCE(?, is_active), " +
            "staff_id = CASE WHEN ?::boolean THEN ? ELSE staff_id END, " +
            "service_id = CASE WHEN ?::boolean THEN ? ELSE service_id END, " +
            "updated_at = NOW() WHERE id = ?",
            body.get("category") != null ? str(body.get("category")) : null,
            body.get("type") != null ? str(body.get("type")) : null,
            body.get("value") != null ? toDecimal(body.get("value")) : null,
            body.get("description"),
            body.get("isActive"),
            body.containsKey("staffId"), toLong(body.get("staffId")),
            body.containsKey("serviceId"), toLong(body.get("serviceId")),
            id
        );
        return getRuleById(id);
    }

    @PutMapping("/api/commission-rules/{id}/deactivate")
    public Map<String, Object> deactivateRule(@PathVariable Long id) {
        jdbc.update("UPDATE commission_rules SET is_active = false, updated_at = NOW() WHERE id = ?", id);
        return getRuleById(id);
    }

    @DeleteMapping("/api/commission-rules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRule(@PathVariable Long id) {
        jdbc.update("DELETE FROM commission_rules WHERE id = ?", id);
    }

    @DeleteMapping("/api/commission-rules/business/{businessId}/all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAllRulesForBusiness(@PathVariable Long businessId) {
        jdbc.update("DELETE FROM commission_rules WHERE business_id = ?", businessId);
    }

    private Map<String, Object> getRuleById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM commission_rules WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Commission rule not found");
        return rows.get(0);
    }

    // ── COMMISSIONS ──────────────────────────────────────────────────────────

    @GetMapping("/api/commissions/business/{businessId}/staff/{staffId}")
    public List<Map<String, Object>> getCommissions(@PathVariable Long businessId,
                                                     @PathVariable Long staffId) {
        return jdbc.queryForList(
            "SELECT * FROM commissions WHERE business_id = ? AND staff_id = ? ORDER BY commission_date DESC, created_at DESC",
            businessId, staffId);
    }

    @GetMapping("/api/commissions/business/{businessId}/staff/{staffId}/pending")
    public List<Map<String, Object>> getPendingCommissions(@PathVariable Long businessId,
                                                            @PathVariable Long staffId) {
        return jdbc.queryForList(
            "SELECT * FROM commissions WHERE business_id = ? AND staff_id = ? AND status = 'PENDING' ORDER BY commission_date DESC",
            businessId, staffId);
    }

    @GetMapping("/api/commissions/business/{businessId}/staff/{staffId}/total-pending")
    public Map<String, Object> getTotalPending(@PathVariable Long businessId,
                                                @PathVariable Long staffId) {
        Map<String, Object> row = jdbc.queryForMap(
            "SELECT COALESCE(SUM(commission_amount), 0) AS total FROM commissions " +
            "WHERE business_id = ? AND staff_id = ? AND status = 'PENDING'",
            businessId, staffId);
        return Map.of("totalPending", row.get("total"));
    }

    @PutMapping("/api/commissions/{id}/cancel")
    public Map<String, Object> cancelCommission(@PathVariable Long id) {
        int rows = jdbc.update(
            "UPDATE commissions SET status = 'CANCELLED', updated_at = NOW() WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Commission not found");
        List<Map<String, Object>> result = jdbc.queryForList("SELECT * FROM commissions WHERE id = ?", id);
        return result.get(0);
    }

    @PutMapping("/api/commissions/appointment/{appointmentId}/cancel")
    public Map<String, Object> cancelCommissionByAppointment(@PathVariable Long appointmentId) {
        int rows = jdbc.update(
            "UPDATE commissions SET status = 'CANCELLED', updated_at = NOW() WHERE appointment_id = ?",
            appointmentId);
        if (rows == 0) {  // #134: don't 200 when there was nothing to cancel
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                "No commissions for appointment " + appointmentId);
        }
        return Map.of("cancelled", rows);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /**
     * #180: a PERCENTAGE rule's value is a percent (0–100); a FIXED rule's value is a
     * currency amount (≥ 0). Anything else is a 400 rather than a silently absurd rule.
     */
    private static void validateRuleValue(String type, BigDecimal value) {
        if (value == null) return;
        if (value.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "commission value must not be negative");
        }
        if ("PERCENTAGE".equalsIgnoreCase(type) && value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "PERCENTAGE commission value must be between 0 and 100");
        }
    }

    private Long toLong(Object v) {
        if (v == null) return null;
        try { return Long.parseLong(v.toString()); } catch (Exception e) { return null; }
    }

    private BigDecimal toDecimal(Object v) {
        if (v == null) return BigDecimal.ZERO;
        try { return new BigDecimal(v.toString()); } catch (Exception e) { return BigDecimal.ZERO; }
    }

    private String str(Object v) {
        return v == null ? null : v.toString();
    }
}

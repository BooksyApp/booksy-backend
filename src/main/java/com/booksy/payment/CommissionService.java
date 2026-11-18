package com.booksy.payment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.dto.CommissionRuleRequest;

/**
 * #72: the SQL + rule logic behind {@link CommissionController}.
 *
 * Commission Rules — what % or flat fee each staff member earns per category.
 * Commissions     — calculated earnings per sale/appointment.
 *
 * Rule targeting (#180): a rule is scoped by any combination of {@code staff_id},
 * {@code service_id} and {@code category}; NULL means "matches any". The most specific
 * active rule wins, scored by {@link CommissionApiImpl}: staff match = 4, service = 2,
 * category = 1. A PERCENTAGE rule's {@code value} is 0–100; a FIXED rule's is ≥ 0.
 */
@Service
public class CommissionService {

    private final JdbcTemplate jdbc;

    public CommissionService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // #17 (salon-hub): these controllers return raw JdbcTemplate Map<String,Object>
    // rows straight to the client — unlike a typed record/DTO, Jackson never touches
    // the keys, so a bare `SELECT *` shipped snake_case column names verbatim while
    // every frontend TS interface (Commission, CommissionRule) declares camelCase.
    // Confirmed live: the manager UI's Commissions tab crashed — `commission
    // .saleAmount.toFixed(2)` threw because the real key was `sale_amount`, so
    // `.saleAmount` was `undefined`. Column aliases make Postgres emit the camelCase
    // key directly instead of relying on a naming-strategy conversion raw Maps don't
    // go through.
    // #180 (V19__commission_rules_drop_category_id.sql) already dropped category_id as
    // dead weight — nothing ever resolved rules by it, only by staff_id/service_id/
    // category — so it's correctly absent here too, not just missed.
    private static final String RULE_COLUMNS =
        "id, business_id AS \"businessId\", staff_id AS \"staffId\", service_id AS \"serviceId\", "
        + "category, type, value, description, "
        + "is_active AS \"isActive\", created_at AS \"createdAt\", updated_at AS \"updatedAt\"";

    private static final String COMMISSION_COLUMNS =
        "id, business_id AS \"businessId\", staff_id AS \"staffId\", appointment_id AS \"appointmentId\", "
        + "service_id AS \"serviceId\", sale_id AS \"saleId\", category, sale_amount AS \"saleAmount\", "
        + "commission_amount AS \"commissionAmount\", status, commission_date AS \"commissionDate\", "
        + "payment_id AS \"paymentId\", notes, created_at AS \"createdAt\", updated_at AS \"updatedAt\"";

    // ── COMMISSION RULES ─────────────────────────────────────────────────────

    public List<Map<String, Object>> rulesByBusiness(Long businessId) {
        return jdbc.queryForList(
            "SELECT " + RULE_COLUMNS + " FROM commission_rules "
            + "WHERE business_id = ? AND is_active = true ORDER BY category, staff_id NULLS LAST",
            businessId);
    }

    public List<Map<String, Object>> rulesByCategory(Long businessId, String category) {
        return jdbc.queryForList(
            "SELECT " + RULE_COLUMNS + " FROM commission_rules "
            + "WHERE business_id = ? AND category = ? AND is_active = true",
            businessId, category.toUpperCase());
    }

    public List<Map<String, Object>> rulesByStaff(Long businessId, Long staffId) {
        return jdbc.queryForList(
            "SELECT " + RULE_COLUMNS + " FROM commission_rules "
            + "WHERE business_id = ? AND (staff_id = ? OR staff_id IS NULL) AND is_active = true "
            + "ORDER BY staff_id NULLS LAST",
            businessId, staffId);
    }

    private void requireOwnedBy(String table, Long id, Long businessId, String notFound) {
        if (id == null || businessId == null) return;
        // table is one of two constants above, never user input.
        Long owner = jdbc.query("SELECT business_id FROM " + table + " WHERE id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, id);
        if (owner == null || !owner.equals(businessId)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, notFound);
        }
    }

    public Map<String, Object> createRule(CommissionRuleRequest req) {
        String type = req.type() != null ? req.type() : "PERCENTAGE";
        BigDecimal value = req.value() != null ? req.value() : BigDecimal.ZERO;
        validateRuleValue(type, value);   // #180
        // The staff member and service must be this salon's: the tenant check sees only
        // businessId, so a rule could be written against another salon's stylist.
        requireOwnedBy("staff", req.staffId(), req.businessId(), "Staff member not found");
        requireOwnedBy("services", req.serviceId(), req.businessId(), "Service not found");
        Long id = jdbc.queryForObject(
            "INSERT INTO commission_rules (business_id, staff_id, service_id, category, type, value, description, is_active) " +
            "VALUES (?,?,?,?,?,?,?,?) RETURNING id",
            Long.class,
            req.businessId(), req.staffId(), req.serviceId(),
            req.category() != null ? req.category() : "DEFAULT",
            type,
            value,
            req.description(),
            req.isActive() != null ? req.isActive() : Boolean.TRUE
        );
        return getRuleById(id);
    }

    /**
     * #176: {@code staffId}/{@code serviceId} "key present with null value" clears the
     * column (staff- or service-specific rule → global). COALESCE can't express that,
     * so each is gated on a "was the key sent?" boolean — which is why this takes the
     * raw body rather than a record.
     */
    public Map<String, Object> updateRule(Long id, Map<String, Object> body) {
        // #180: if the value is being changed, validate it against the effective type
        // (the one in the request, or the rule's current type when not being changed).
        if (body.get("value") != null) {
            String effectiveType = body.get("type") != null ? str(body.get("type")) : jdbc.query(
                "SELECT type FROM commission_rules WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, id);
            validateRuleValue(effectiveType, toDecimal(body.get("value")));
        }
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

    public Map<String, Object> deactivateRule(Long id) {
        jdbc.update("UPDATE commission_rules SET is_active = false, updated_at = NOW() WHERE id = ?", id);
        return getRuleById(id);
    }

    public void deleteRule(Long id) {
        jdbc.update("DELETE FROM commission_rules WHERE id = ?", id);
    }

    public void deleteAllRulesForBusiness(Long businessId) {
        jdbc.update("DELETE FROM commission_rules WHERE business_id = ?", businessId);
    }

    public Map<String, Object> getRuleById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT " + RULE_COLUMNS + " FROM commission_rules WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Commission rule not found");
        return rows.get(0);
    }

    // ── COMMISSIONS ──────────────────────────────────────────────────────────

    public List<Map<String, Object>> commissions(Long businessId, Long staffId) {
        return jdbc.queryForList(
            "SELECT " + COMMISSION_COLUMNS + " FROM commissions "
            + "WHERE business_id = ? AND staff_id = ? ORDER BY commission_date DESC, created_at DESC",
            businessId, staffId);
    }

    public List<Map<String, Object>> pendingCommissions(Long businessId, Long staffId) {
        return jdbc.queryForList(
            "SELECT " + COMMISSION_COLUMNS + " FROM commissions "
            + "WHERE business_id = ? AND staff_id = ? AND status = 'PENDING' ORDER BY commission_date DESC",
            businessId, staffId);
    }

    /** FG-W2-10: one day's commissions for the team member whose login is {@code email} (none if they have no staff record here). */
    public Map<String, Object> myEarnings(Long businessId, String email, LocalDate date) {
        List<Long> staff = jdbc.queryForList(
            "SELECT s.id FROM staff s JOIN users u ON u.id = s.user_id "
            + "WHERE s.business_id = ? AND s.is_active = TRUE AND LOWER(u.email) = LOWER(?)",
            Long.class, businessId, email);
        if (staff.isEmpty()) return Map.of("date", date, "total", BigDecimal.ZERO, "count", 0);
        Map<String, Object> row = jdbc.queryForMap(
            "SELECT COALESCE(SUM(commission_amount), 0) AS total, COUNT(*) AS count FROM commissions "
            + "WHERE business_id = ? AND staff_id = ? AND commission_date = ? AND status <> 'CANCELLED'",
            businessId, staff.get(0), date);
        return Map.of("date", date, "total", row.get("total"), "count", row.get("count"));
    }

    public Map<String, Object> totalPending(Long businessId, Long staffId) {
        Map<String, Object> row = jdbc.queryForMap(
            "SELECT COALESCE(SUM(commission_amount), 0) AS total FROM commissions " +
            "WHERE business_id = ? AND staff_id = ? AND status = 'PENDING'",
            businessId, staffId);
        return Map.of("totalPending", row.get("total"));
    }

    public Map<String, Object> cancelCommission(Long id) {
        int rows = jdbc.update(
            "UPDATE commissions SET status = 'CANCELLED', updated_at = NOW() WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Commission not found");
        List<Map<String, Object>> result = jdbc.queryForList(
            "SELECT " + COMMISSION_COLUMNS + " FROM commissions WHERE id = ?", id);
        return result.get(0);
    }

    public Map<String, Object> cancelCommissionByAppointment(Long appointmentId) {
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
    static void validateRuleValue(String type, BigDecimal value) {
        if (value == null) return;
        if (value.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "commission value must not be negative");
        }
        if ("PERCENTAGE".equalsIgnoreCase(type) && value.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "PERCENTAGE commission value must be between 0 and 100");
        }
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        try { return Long.parseLong(v.toString()); } catch (Exception e) { return null; }
    }

    private static BigDecimal toDecimal(Object v) {
        if (v == null) return BigDecimal.ZERO;
        try { return new BigDecimal(v.toString()); } catch (Exception e) { return BigDecimal.ZERO; }
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }
}

package com.booksy.growth.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.dto.PromoCodeRequest;

/**
 * #303: promo / discount codes. {@link #validate} returns the discount a code
 * would apply to a subtotal (without consuming a use); {@link #consume} bumps the
 * usage counter when a sale actually applies it.
 */
@Service
public class PromoService {

    private final JdbcTemplate jdbc;

    public PromoService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Map<String, Object> create(long businessId, PromoCodeRequest req) {
        String type = req.type().toUpperCase();
        if (!type.equals("PERCENT") && !type.equals("FIXED")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "type must be PERCENT or FIXED");
        }
        if ("PERCENT".equals(type) && req.value().compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "a PERCENT code cannot exceed 100");
        }
        try {
            Long id = jdbc.queryForObject(
                    "INSERT INTO promo_codes (business_id, code, type, value, max_uses, valid_from, valid_to, active) "
                    + "VALUES (?, ?, ?, ?, ?, ?, ?, COALESCE(?, true)) RETURNING id",
                    Long.class, businessId, req.code().trim().toUpperCase(), type, req.value(),
                    req.maxUses(), req.validFrom(), req.validTo(), req.active());
            return byId(id);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A promo code with that code already exists");
        }
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(long businessId) {
        return jdbc.queryForList(
                "SELECT * FROM promo_codes WHERE business_id = ? ORDER BY created_at DESC", businessId);
    }

    @Transactional
    public Map<String, Object> deactivate(long businessId, long id) {
        int n = jdbc.update("UPDATE promo_codes SET active = false, updated_at = NOW() "
                + "WHERE id = ? AND business_id = ?", id, businessId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Promo code not found");
        return byId(id);
    }

    /** The discount {@code code} applies to {@code subtotal} right now, or a 4xx. */
    @Transactional(readOnly = true)
    public BigDecimal validate(long businessId, String code, BigDecimal subtotal) {
        return discount(businessId, code, subtotal, true);
    }

    /**
     * The discount a booking was promised when it reserved a use of the code. Its use is
     * already counted, so neither the limit nor the dates are checked again — the customer
     * was quoted this price.
     */
    @Transactional(readOnly = true)
    public BigDecimal discountForReserved(long businessId, String code, BigDecimal subtotal) {
        return discount(businessId, code, subtotal, false);
    }

    /**
     * Takes one use of the code for a booking, atomically: it fails once the limit is
     * reached. Uses used to be counted only at the till, so any number of customers could
     * book with a 5-use code and the sixth one's payment was then refused at the till.
     */
    @Transactional
    public boolean reserve(long businessId, String code) {
        return jdbc.update("UPDATE promo_codes SET uses = uses + 1, updated_at = NOW() "
                + "WHERE business_id = ? AND code = ? AND active "
                + "AND (max_uses IS NULL OR uses < max_uses)", businessId,
                code == null ? "" : code.trim().toUpperCase()) == 1;
    }

    private BigDecimal discount(long businessId, String code, BigDecimal subtotal, boolean enforce) {
        Map<String, Object> row;
        try {
            row = jdbc.queryForMap(
                    "SELECT * FROM promo_codes WHERE business_id = ? AND code = ?",
                    businessId, code == null ? "" : code.trim().toUpperCase());
        } catch (org.springframework.dao.EmptyResultDataAccessException e) {
            // A code is always one salon's own. Say so when it exists elsewhere, so the customer does
            // not keep retyping a real code in the wrong salon; nothing about the other salon is told.
            Integer elsewhere = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM promo_codes WHERE code = ? AND business_id <> ?",
                    Integer.class, code == null ? "" : code.trim().toUpperCase(), businessId);
            if (elsewhere != null && elsewhere > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu promo kod bu salona aid deyil");
            }
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Belə promo kod yoxdur");
        }
        if (enforce && !Boolean.TRUE.equals(row.get("active"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu promo kod artıq aktiv deyil");
        }
        LocalDateTime now = LocalDateTime.now();
        if (enforce && ts(row.get("valid_from")) != null && now.isBefore(ts(row.get("valid_from")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu promo kodun vaxtı hələ başlamayıb");
        }
        if (enforce && ts(row.get("valid_to")) != null && now.isAfter(ts(row.get("valid_to")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu promo kodun vaxtı bitib");
        }
        Integer maxUses = (Integer) row.get("max_uses");
        Integer uses = (Integer) row.get("uses");
        if (enforce && maxUses != null && uses != null && uses >= maxUses) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu promo kod artıq tam istifadə olunub");
        }
        BigDecimal base = subtotal == null ? BigDecimal.ZERO : subtotal;
        BigDecimal value = (BigDecimal) row.get("value");
        BigDecimal discount = "PERCENT".equals(row.get("type"))
                ? base.multiply(value).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                : value;
        return discount.min(base).max(BigDecimal.ZERO);
    }

    /** Called by a sale that applied the code — increments the usage counter. */
    @Transactional
    public void consume(long businessId, String code) {
        jdbc.update("UPDATE promo_codes SET uses = uses + 1, updated_at = NOW() "
                + "WHERE business_id = ? AND code = ?", businessId,
                code == null ? "" : code.trim().toUpperCase());
    }

    private Map<String, Object> byId(long id) {
        return jdbc.queryForMap("SELECT * FROM promo_codes WHERE id = ?", id);
    }

    private static LocalDateTime ts(Object o) {
        return o instanceof java.sql.Timestamp t ? t.toLocalDateTime() : null;
    }
}

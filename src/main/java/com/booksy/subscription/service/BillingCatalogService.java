package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** Admin CRUD for the two fixed-price catalogues: promotion packages and message packs. */
@Service
@RequiredArgsConstructor
public class BillingCatalogService {

    private final JdbcTemplate jdbc;

    // ----- promotion packages -----

    public List<Map<String, Object>> promotionPackages(String country) {
        List<Map<String, Object>> rows = country == null
                ? jdbc.queryForList("SELECT * FROM promotion_packages ORDER BY country_code, sort_order, days")
                : jdbc.queryForList("SELECT * FROM promotion_packages WHERE country_code = ? ORDER BY sort_order, days",
                        country.toUpperCase());
        List<Map<String, Object>> out = new ArrayList<>();
        rows.forEach(r -> out.add(CatalogViews.promotionPackage(r)));
        return out;
    }

    public Map<String, Object> createPromotionPackage(Map<String, Object> b) {
        String country = BillingPlanService.country(b);
        requireName(b);
        int days = BillingPlanService.intOr(b, "days", 0);
        BigDecimal price = positive(b, "price");
        UUID id = jdbc.queryForObject(
                "INSERT INTO promotion_packages (country_code, name_az, name_en, name_ru, days, price, currency, active, sort_order) "
                + "VALUES (?,?,?,?,?,?,?,?,?) RETURNING public_id", UUID.class,
                country, BillingPlanService.str(b, "nameAz"), BillingPlanService.str(b, "nameEn"),
                BillingPlanService.str(b, "nameRu"), checkDays(days), price, currency(b),
                BillingPlanService.bool(b, "active", true), BillingPlanService.intOr(b, "sortOrder", 0));
        return promotionPackage(id);
    }

    public Map<String, Object> updatePromotionPackage(UUID id, Map<String, Object> b) {
        Map<String, Object> cur = promotionPackageRow(id);
        if (b.containsKey("nameAz")) requireName(b);
        jdbc.update("UPDATE promotion_packages SET name_az = COALESCE(?, name_az), name_en = ?, name_ru = ?, "
                + "days = COALESCE(?, days), price = COALESCE(?, price), currency = COALESCE(?, currency), "
                + "active = COALESCE(?, active), sort_order = COALESCE(?, sort_order), updated_at = NOW() WHERE id = ?",
                BillingPlanService.str(b, "nameAz"),
                b.containsKey("nameEn") ? BillingPlanService.str(b, "nameEn") : cur.get("name_en"),
                b.containsKey("nameRu") ? BillingPlanService.str(b, "nameRu") : cur.get("name_ru"),
                b.containsKey("days") ? checkDays(BillingPlanService.intOr(b, "days", 0)) : null,
                b.containsKey("price") ? positive(b, "price") : null,
                b.containsKey("currency") ? currency(b) : null,
                b.containsKey("active") ? BillingPlanService.bool(b, "active", true) : null,
                b.containsKey("sortOrder") ? BillingPlanService.intOr(b, "sortOrder", 0) : null,
                ((Number) cur.get("id")).longValue());
        return promotionPackage(id);
    }

    /**
     * Hard-deletes a package that no salon has ever bought. A package referenced by a salon promotion is refused
     * with 409 (the admin should deactivate it instead). Returns the deleted package's view for the audit entry.
     */
    public Map<String, Object> deletePromotionPackage(UUID id) {
        Map<String, Object> row = promotionPackageRow(id);
        long dbId = ((Number) row.get("id")).longValue();
        Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM salon_promotions WHERE package_id = ?", Integer.class, dbId);
        if (used != null && used > 0) throw packageInUse();
        try {
            jdbc.update("DELETE FROM promotion_packages WHERE id = ?", dbId);
        } catch (DataIntegrityViolationException e) {
            throw packageInUse(); // a purchase slipped in between the check and the delete
        }
        return CatalogViews.promotionPackage(row);
    }

    static ResponseStatusException packageInUse() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Bu paket alınıb: silmək olmaz, qeyri-aktiv et");
    }

    private Map<String, Object> promotionPackage(UUID id) {
        return CatalogViews.promotionPackage(promotionPackageRow(id));
    }

    private Map<String, Object> promotionPackageRow(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM promotion_packages WHERE public_id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Package not found");
        return rows.get(0);
    }

    // ----- message packs -----

    public List<Map<String, Object>> messagePacks(String country) {
        List<Map<String, Object>> rows = country == null
                ? jdbc.queryForList("SELECT * FROM message_packs ORDER BY country_code, channel, sort_order, quantity")
                : jdbc.queryForList("SELECT * FROM message_packs WHERE country_code = ? ORDER BY channel, sort_order, quantity",
                        country.toUpperCase());
        List<Map<String, Object>> out = new ArrayList<>();
        rows.forEach(r -> out.add(CatalogViews.pack(r)));
        return out;
    }

    public Map<String, Object> createMessagePack(Map<String, Object> b) {
        String country = BillingPlanService.country(b);
        requireName(b);
        UUID id = jdbc.queryForObject(
                "INSERT INTO message_packs (country_code, channel, name_az, name_en, name_ru, quantity, price, currency, active, sort_order) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING public_id", UUID.class,
                country, channel(b), BillingPlanService.str(b, "nameAz"), BillingPlanService.str(b, "nameEn"),
                BillingPlanService.str(b, "nameRu"), quantity(BillingPlanService.intOr(b, "quantity", 0)), positive(b, "price"),
                currency(b), BillingPlanService.bool(b, "active", true), BillingPlanService.intOr(b, "sortOrder", 0));
        return CatalogViews.pack(messagePackRow(id));
    }

    public Map<String, Object> updateMessagePack(UUID id, Map<String, Object> b) {
        Map<String, Object> cur = messagePackRow(id);
        if (b.containsKey("nameAz")) requireName(b);
        jdbc.update("UPDATE message_packs SET channel = COALESCE(?, channel), name_az = COALESCE(?, name_az), "
                + "name_en = ?, name_ru = ?, quantity = COALESCE(?, quantity), price = COALESCE(?, price), "
                + "currency = COALESCE(?, currency), active = COALESCE(?, active), sort_order = COALESCE(?, sort_order), "
                + "updated_at = NOW() WHERE id = ?",
                b.containsKey("channel") ? channel(b) : null, BillingPlanService.str(b, "nameAz"),
                b.containsKey("nameEn") ? BillingPlanService.str(b, "nameEn") : cur.get("name_en"),
                b.containsKey("nameRu") ? BillingPlanService.str(b, "nameRu") : cur.get("name_ru"),
                b.containsKey("quantity") ? quantity(BillingPlanService.intOr(b, "quantity", 0)) : null,
                b.containsKey("price") ? positive(b, "price") : null,
                b.containsKey("currency") ? currency(b) : null,
                b.containsKey("active") ? BillingPlanService.bool(b, "active", true) : null,
                b.containsKey("sortOrder") ? BillingPlanService.intOr(b, "sortOrder", 0) : null,
                ((Number) cur.get("id")).longValue());
        return CatalogViews.pack(messagePackRow(id));
    }

    private Map<String, Object> messagePackRow(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM message_packs WHERE public_id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Pack not found");
        return rows.get(0);
    }

    // ----- validation -----

    private static void requireName(Map<String, Object> b) {
        String n = BillingPlanService.str(b, "nameAz");
        if (n == null || n.length() > 80) throw BillingPlanService.bad("nameAz is required (max 80)");
    }

    private static BigDecimal positive(Map<String, Object> b, String key) {
        BigDecimal v = BillingPlanService.decimal(b, key);
        if (v == null || v.signum() <= 0 || v.compareTo(new BigDecimal("100000")) > 0)
            throw BillingPlanService.bad(key + " must be greater than 0");
        return v;
    }

    private static int checkDays(int days) {
        if (days < 1 || days > 365) throw BillingPlanService.bad("days must be 1..365");
        return days;
    }

    private static int quantity(int q) {
        if (q < 1 || q > 1_000_000) throw BillingPlanService.bad("quantity must be at least 1");
        return q;
    }

    private static String currency(Map<String, Object> b) {
        String c = BillingPlanService.str(b, "currency");
        if (c == null || !c.matches("[A-Za-z]{3}")) throw BillingPlanService.bad("currency must be an ISO code");
        return c.toUpperCase();
    }

    private static String channel(Map<String, Object> b) {
        String c = BillingPlanService.str(b, "channel");
        if (c == null || !(c.equalsIgnoreCase("WHATSAPP") || c.equalsIgnoreCase("SMS")))
            throw BillingPlanService.bad("channel must be WHATSAPP or SMS");
        return c.toUpperCase();
    }
}

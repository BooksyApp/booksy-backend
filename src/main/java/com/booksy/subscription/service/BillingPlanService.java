package com.booksy.subscription.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.payments.billing.BillingProvider;
import com.booksy.platform.pricing.SalonPriceOverrides;

/**
 * Subscription plans, priced per country by the ops admin. The payment provider holds no copy:
 * the amount is passed inline whenever someone is charged. A salon can have its own price for a
 * plan ({@link SalonPriceOverrides}); {@link #priceFor} is the one place that resolves it.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class BillingPlanService {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final JdbcTemplate jdbc;
    private final BillingProvider provider;
    private final SalonPriceOverrides overrides;

    // ----- admin -----

    public List<Map<String, Object>> adminList(String country) {
        String sql = "SELECT * FROM billing_plans " + (country == null ? "" : "WHERE country_code = ? ")
                + "ORDER BY country_code, sort_order, id";
        List<Map<String, Object>> rows = country == null ? jdbc.queryForList(sql)
                : jdbc.queryForList(sql, country.toUpperCase());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(view(r, true));
        return out;
    }

    public Map<String, Object> create(Map<String, Object> body) {
        String country = country(body);
        String key = str(body, "planKey");
        if (key == null || !key.matches("[a-z0-9_-]{1,32}")) throw bad("planKey must be a-z, 0-9, _ or - (max 32)");
        validate(body);
        Integer clash = jdbc.queryForObject(
                "SELECT COUNT(*) FROM billing_plans WHERE country_code = ? AND plan_key = ?",
                Integer.class, country, key);
        if (clash != null && clash > 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Plan key already exists for this country");
        UUID publicId = jdbc.queryForObject(
                "INSERT INTO billing_plans (country_code, plan_key, name_az, name_en, name_ru, monthly_price, currency, "
                + "trial_days, max_staff, features, active, sort_order, provider) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?::jsonb,?,?,?) RETURNING public_id",
                UUID.class, country, key, str(body, "nameAz"), str(body, "nameEn"), str(body, "nameRu"),
                decimal(body, "monthlyPrice"), str(body, "currency").toUpperCase(), intOr(body, "trialDays", 0),
                nullableInt(body, "maxStaff"), featuresJson(body), bool(body, "active", true),
                intOr(body, "sortOrder", 0), provider.id());
        return view(publicId);
    }

    public Map<String, Object> update(UUID publicId, Map<String, Object> body) {
        Map<String, Object> cur = row(publicId);
        // country and key are identity.
        validate(body);
        jdbc.update("UPDATE billing_plans SET name_az = COALESCE(?, name_az), name_en = ?, name_ru = ?, "
                + "monthly_price = COALESCE(?, monthly_price), currency = COALESCE(?, currency), "
                + "trial_days = COALESCE(?, trial_days), max_staff = ?, features = COALESCE(?::jsonb, features), "
                + "active = COALESCE(?, active), sort_order = COALESCE(?, sort_order), updated_at = NOW() WHERE id = ?",
                str(body, "nameAz"), body.containsKey("nameEn") ? str(body, "nameEn") : cur.get("name_en"),
                body.containsKey("nameRu") ? str(body, "nameRu") : cur.get("name_ru"),
                body.containsKey("monthlyPrice") ? decimal(body, "monthlyPrice") : null,
                body.containsKey("currency") ? str(body, "currency").toUpperCase() : null,
                body.containsKey("trialDays") ? intOr(body, "trialDays", 0) : null,
                body.containsKey("maxStaff") ? nullableInt(body, "maxStaff") : cur.get("max_staff"),
                body.containsKey("features") ? featuresJson(body) : null,
                body.containsKey("active") ? bool(body, "active", true) : null,
                body.containsKey("sortOrder") ? intOr(body, "sortOrder", 0) : null,
                ((Number) cur.get("id")).longValue());
        return view(publicId);
    }

    private Map<String, Object> view(UUID publicId) {
        return view(row(publicId), true);
    }

    // ----- salon-facing -----

    /** Active plans for a country, for the hub's plan chooser. */
    public List<Map<String, Object>> activeForCountry(String country) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM billing_plans WHERE country_code = ? AND active ORDER BY sort_order, id",
                country == null ? "" : country.toUpperCase())) {
            out.add(view(r, false));
        }
        return out;
    }

    /** Active plans with the price this salon pays (its override, else the country default). */
    public List<Map<String, Object>> activeForSalon(long businessId, String country) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT * FROM billing_plans WHERE country_code = ? AND active ORDER BY sort_order, id",
                country == null ? "" : country.toUpperCase())) {
            out.add(viewForSalon(r, businessId));
        }
        return out;
    }

    /** A plan row as the salon sees it: monthlyPrice/currency are effective, the default rides along. */
    public Map<String, Object> viewForSalon(Map<String, Object> r, long businessId) {
        Map<String, Object> m = view(r, false);
        SalonPriceOverrides.Price p = priceFor(businessId, r);
        m.put("monthlyPrice", p.amount());
        m.put("currency", p.currency());
        m.put("overridden", p.overridden());
        m.put("defaultPrice", p.defaultAmount());
        m.put("defaultCurrency", p.defaultCurrency());
        return m;
    }

    /** Override-or-default monthly price of a billing_plans row for one salon. */
    public SalonPriceOverrides.Price priceFor(long businessId, Map<String, Object> planRow) {
        return overrides.effective(businessId, SalonPriceOverrides.Kind.PLAN, ((Number) planRow.get("id")).longValue(),
                (BigDecimal) planRow.get("monthly_price"), (String) planRow.get("currency"));
    }

    public Map<String, Object> planRowById(long planId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM billing_plans WHERE id = ?", planId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
        return rows.get(0);
    }

    public Map<String, Object> activeByPublicId(UUID publicId, String country) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT * FROM billing_plans WHERE public_id = ? AND active AND country_code = ?",
                publicId, country == null ? "" : country.toUpperCase());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not available");
        return rows.get(0);
    }

    // ----- helpers -----

    Map<String, Object> view(Map<String, Object> r, boolean admin) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(r.get("public_id")));
        m.put("country", r.get("country_code"));
        m.put("planKey", r.get("plan_key"));
        m.put("nameAz", r.get("name_az"));
        m.put("nameEn", r.get("name_en"));
        m.put("nameRu", r.get("name_ru"));
        m.put("monthlyPrice", r.get("monthly_price"));
        m.put("currency", r.get("currency"));
        m.put("trialDays", r.get("trial_days"));
        m.put("maxStaff", r.get("max_staff"));
        m.put("features", parseJson(r.get("features")));
        m.put("active", r.get("active"));
        m.put("sortOrder", r.get("sort_order"));
        return m;
    }

    private Map<String, Object> row(UUID publicId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM billing_plans WHERE public_id = ?", publicId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
        return rows.get(0);
    }

    private void validate(Map<String, Object> b) {
        if (b.containsKey("monthlyPrice")) {
            BigDecimal v = decimal(b, "monthlyPrice");
            if (v == null || v.signum() < 0 || v.compareTo(new BigDecimal("100000")) > 0) throw bad("monthlyPrice must be 0..100000");
        }
        if (b.containsKey("currency") && (str(b, "currency") == null || !str(b, "currency").matches("[A-Za-z]{3}")))
            throw bad("currency must be an ISO code");
        if (b.containsKey("trialDays")) {
            int d = intOr(b, "trialDays", 0);
            if (d < 0 || d > 90) throw bad("trialDays must be 0..90");
        }
        if (b.containsKey("maxStaff") && b.get("maxStaff") != null && nullableInt(b, "maxStaff") < 1) throw bad("maxStaff must be at least 1");
        if (b.containsKey("nameAz") && (str(b, "nameAz") == null || str(b, "nameAz").length() > 80)) throw bad("nameAz is required (max 80)");
    }

    static String country(Map<String, Object> b) {
        String c = str(b, "country");
        if (c == null || !c.matches("[A-Za-z]{2}")) throw bad("country must be a 2-letter code");
        return c.toUpperCase();
    }

    private String featuresJson(Map<String, Object> b) {
        Object f = b.get("features");
        if (f == null) return "{}";
        try {
            JsonNode n = MAPPER.valueToTree(f);
            if (!n.isObject()) throw bad("features must be an object by locale");
            return MAPPER.writeValueAsString(n);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw bad("features is not valid");
        }
    }

    private Object parseJson(Object o) {
        try {
            return o == null ? Map.of() : MAPPER.readValue(String.valueOf(o), Object.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    static String str(Map<String, Object> b, String k) {
        Object v = b.get(k);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    static BigDecimal decimal(Map<String, Object> b, String k) {
        Object v = b.get(k);
        if (v == null) return null;
        try {
            return new BigDecimal(String.valueOf(v)).setScale(2, java.math.RoundingMode.HALF_UP);
        } catch (NumberFormatException e) {
            throw bad(k + " must be a number");
        }
    }

    static int intOr(Map<String, Object> b, String k, int dflt) {
        Object v = b.get(k);
        if (v == null) return dflt;
        try {
            return Integer.parseInt(String.valueOf(v));
        } catch (NumberFormatException e) {
            throw bad(k + " must be a whole number");
        }
    }

    static Integer nullableInt(Map<String, Object> b, String k) {
        return b.get(k) == null || String.valueOf(b.get(k)).isBlank() ? null : intOr(b, k, 0);
    }

    static boolean bool(Map<String, Object> b, String k, boolean dflt) {
        Object v = b.get(k);
        return v == null ? dflt : Boolean.parseBoolean(String.valueOf(v));
    }

    static ResponseStatusException bad(String m) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, m);
    }
}

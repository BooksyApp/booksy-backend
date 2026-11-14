package com.booksy.subscription.service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.subscription.api.PlanAccessApi;
import com.booksy.subscription.api.PlanGrantApi;

/**
 * Plans as data: what a salon's effective plan is, what it unlocks, and the entitlements
 * (legacy, founding, referral, admin) that can lift a salon above what it pays for.
 *
 * <p>Billing itself stays manual. The effective plan is the highest of (a) a paid
 * {@code business_subscriptions} row that is still in date and (b) every live grant.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlanService implements PlanAccessApi, PlanGrantApi {

    public static final String START = "start";
    public static final String PRO = "pro";
    public static final String STUDIO = "studio";

    private static final long FREE_MONTH_DAYS = 30;
    /** A subscription row a few days past its period end is a renewal in flight, not a lapse. */
    private static final int RENEWAL_GRACE_DAYS = 3;

    private final JdbcTemplate jdbc;

    // ------------------------------------------------------------------ PlanAccessApi

    @Override
    public String effectivePlan(long businessId) {
        try {
            return resolve(businessId).planKey();
        } catch (Exception e) {
            // Fail open: a broken lookup must not lock a salon out of what it uses.
            log.warn("Plan lookup failed for business {}, treating as studio: {}", businessId, e.toString());
            return STUDIO;
        }
    }

    @Override
    public boolean hasFeature(long businessId, String featureKey) {
        try {
            List<Integer> required = jdbc.queryForList(
                    "SELECT p.plan_rank FROM plan_features f JOIN subscription_plans p ON p.plan_key = f.min_plan "
                    + "WHERE f.feature_key = ?", Integer.class, featureKey);
            if (required.isEmpty()) return true;
            return rank(effectivePlan(businessId)) >= required.get(0);
        } catch (Exception e) {
            log.warn("Feature check failed for {} / {}: {}", businessId, featureKey, e.toString());
            return true;
        }
    }

    @Override
    public String requiredPlan(String featureKey) {
        List<String> plans = jdbc.queryForList(
                "SELECT min_plan FROM plan_features WHERE feature_key = ?", String.class, featureKey);
        return plans.isEmpty() ? null : plans.get(0);
    }

    @Override
    public int maxStaff(long businessId) {
        try {
            return resolve(businessId).maxStaff();
        } catch (Exception e) {
            return Integer.MAX_VALUE;
        }
    }

    // ------------------------------------------------------------------ PlanGrantApi

    @Override
    @Transactional
    public long grantFreeMonth(long businessId, String source, String note) {
        // Stack after the latest dated grant that is still running, so rewards add up.
        Timestamp latest = jdbc.queryForObject(
                "SELECT MAX(ends_at) FROM business_plan_grants WHERE business_id = ? AND revoked_at IS NULL "
                + "AND ends_at IS NOT NULL AND ends_at > now()", Timestamp.class, businessId);
        LocalDateTime start = latest == null ? LocalDateTime.now() : latest.toLocalDateTime();
        return insertGrant(businessId, PRO, source, start, start.plusDays(FREE_MONTH_DAYS), null, note, "system");
    }

    // ------------------------------------------------------------------ resolution

    /** What a salon has right now and what gives it. */
    public record Resolved(String planKey, int maxStaff, String source, LocalDateTime until) {}

    public Resolved resolve(long businessId) {
        String bestPlan = START;
        int bestRank = 0;
        String source = "NONE";
        LocalDateTime until = null;
        Integer staffOverride = null;

        // (a) the paid subscription, if it is in date
        List<Map<String, Object>> subs = jdbc.queryForList(
                "SELECT plan_key, status, current_period_end FROM business_subscriptions WHERE business_id = ?",
                businessId);
        if (!subs.isEmpty()) {
            Map<String, Object> s = subs.get(0);
            String status = String.valueOf(s.get("status"));
            Timestamp end = (Timestamp) s.get("current_period_end");
            boolean inDate = end == null
                    || end.toLocalDateTime().plusDays(RENEWAL_GRACE_DAYS).isAfter(LocalDateTime.now());
            if (inDate && ("ACTIVE".equals(status) || "TRIALING".equals(status) || "PAST_DUE".equals(status))) {
                String key = canonical(String.valueOf(s.get("plan_key")));
                if (rank(key) > bestRank) {
                    bestPlan = key;
                    bestRank = rank(key);
                    source = "SUBSCRIPTION";
                    until = end == null ? null : end.toLocalDateTime();
                }
            }
        }
        // (b) live grants
        List<Map<String, Object>> grants = jdbc.queryForList(
                "SELECT plan_key, source, ends_at, max_staff FROM business_plan_grants "
                + "WHERE business_id = ? AND revoked_at IS NULL AND starts_at <= now() "
                + "AND (ends_at IS NULL OR ends_at > now())", businessId);
        for (Map<String, Object> g : grants) {
            String key = String.valueOf(g.get("plan_key"));
            if (g.get("max_staff") != null) {
                int cap = ((Number) g.get("max_staff")).intValue();
                staffOverride = staffOverride == null ? cap : Math.max(staffOverride, cap);
            }
            if (rank(key) > bestRank) {
                bestPlan = key;
                bestRank = rank(key);
                source = String.valueOf(g.get("source"));
                Timestamp ends = (Timestamp) g.get("ends_at");
                until = ends == null ? null : ends.toLocalDateTime();
            }
        }
        int planCap = jdbc.queryForObject(
                "SELECT max_staff FROM subscription_plans WHERE plan_key = ?", Integer.class, bestPlan);
        int cap = staffOverride == null ? planCap : Math.max(planCap, staffOverride);
        return new Resolved(bestPlan, cap, source, until);
    }

    /** Admin and Stripe wrote keys before plans were data: starter and premium are start and studio. */
    static String canonical(String key) {
        if (key == null) return START;
        return switch (key.toLowerCase()) {
            case "starter", "start", "free" -> START;
            case "premium", "studio" -> STUDIO;
            case "pro" -> PRO;
            default -> key.toLowerCase();
        };
    }

    int rank(String planKey) {
        List<Integer> r = jdbc.queryForList(
                "SELECT plan_rank FROM subscription_plans WHERE plan_key = ?", Integer.class, planKey);
        return r.isEmpty() ? 0 : r.get(0);
    }

    // ------------------------------------------------------------------ grants (admin)

    @Transactional
    public long insertGrant(long businessId, String planKey, String source, LocalDateTime start,
                            LocalDateTime end, Integer maxStaff, String note, String actor) {
        return jdbc.queryForObject(
                "INSERT INTO business_plan_grants (business_id, plan_key, source, starts_at, ends_at, max_staff, note, created_by) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id", Long.class,
                businessId, planKey, source, Timestamp.valueOf(start),
                end == null ? null : Timestamp.valueOf(end), maxStaff, note, actor);
    }

    @Transactional
    public void revokeGrant(long businessId, long grantId) {
        int rows = jdbc.update("UPDATE business_plan_grants SET revoked_at = now() "
                + "WHERE id = ? AND business_id = ? AND revoked_at IS NULL", grantId, businessId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Grant not found");
    }

    public List<Map<String, Object>> grantsFor(long businessId) {
        return jdbc.queryForList(
                "SELECT id, plan_key, source, starts_at, ends_at, max_staff, note, revoked_at, created_by, created_at "
                + "FROM business_plan_grants WHERE business_id = ? ORDER BY id DESC", businessId);
    }

    // ------------------------------------------------------------------ what the hub shows

    /** Plan, price list in the salon's country, feature lock state, staff headroom. */
    public Map<String, Object> overview(long businessId) {
        Resolved r = resolve(businessId);
        int rank = rank(r.planKey());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("businessId", businessId);
        out.put("planKey", r.planKey());
        out.put("planName", jdbc.queryForObject(
                "SELECT name FROM subscription_plans WHERE plan_key = ?", String.class, r.planKey()));
        out.put("source", r.source());
        out.put("until", r.until());
        out.put("maxStaff", r.maxStaff());
        Integer staff = jdbc.queryForObject(
                "SELECT COUNT(*) FROM staff WHERE business_id = ? AND COALESCE(is_active, TRUE) = TRUE",
                Integer.class, businessId);
        out.put("activeStaff", staff == null ? 0 : staff);

        List<String> country = jdbc.queryForList(
                "SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
        String code = country.isEmpty() ? null : country.get(0);
        out.put("countryCode", code);
        out.put("plans", catalog(code));

        List<Map<String, Object>> features = new ArrayList<>();
        for (Map<String, Object> f : jdbc.queryForList(
                "SELECT f.feature_key, f.label, f.min_plan, p.name AS min_plan_name, p.plan_rank "
                + "FROM plan_features f JOIN subscription_plans p ON p.plan_key = f.min_plan "
                + "ORDER BY f.sort_order, f.feature_key")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", f.get("feature_key"));
            row.put("label", f.get("label"));
            row.put("minPlan", f.get("min_plan"));
            row.put("minPlanName", f.get("min_plan_name"));
            row.put("unlocked", rank >= ((Number) f.get("plan_rank")).intValue());
            features.add(row);
        }
        out.put("features", features);
        return out;
    }

    /** Every active plan with its monthly price in this country; price null when none is set. */
    public List<Map<String, Object>> catalog(String countryCode) {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> p : jdbc.queryForList(
                "SELECT plan_key, name, plan_rank, max_staff FROM subscription_plans WHERE active ORDER BY plan_rank")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", p.get("plan_key"));
            row.put("name", p.get("name"));
            row.put("rank", p.get("plan_rank"));
            row.put("maxStaff", p.get("max_staff"));
            List<Map<String, Object>> price = countryCode == null ? List.of() : jdbc.queryForList(
                    "SELECT monthly_price, currency FROM plan_prices WHERE plan_key = ? AND country_code = ?",
                    p.get("plan_key"), countryCode);
            row.put("monthlyPrice", price.isEmpty() ? null : price.get(0).get("monthly_price"));
            row.put("currency", price.isEmpty() ? null : price.get(0).get("currency"));
            rows.add(row);
        }
        return rows;
    }

    // ------------------------------------------------------------------ admin catalog

    public Map<String, Object> adminCatalog() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("plans", jdbc.queryForList(
                "SELECT plan_key, name, plan_rank, max_staff, active FROM subscription_plans ORDER BY plan_rank"));
        out.put("prices", jdbc.queryForList(
                "SELECT plan_key, country_code, monthly_price, currency FROM plan_prices ORDER BY country_code, plan_key"));
        out.put("features", jdbc.queryForList(
                "SELECT feature_key, min_plan, label FROM plan_features ORDER BY sort_order, feature_key"));
        out.put("countries", jdbc.queryForList(
                "SELECT code, name, currency FROM supported_countries ORDER BY name"));
        return out;
    }

    @Transactional
    public void setPrice(String planKey, String countryCode, java.math.BigDecimal price, String actor) {
        if (price == null || price.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A price must be zero or more");
        }
        List<String> currency = jdbc.queryForList(
                "SELECT currency FROM supported_countries WHERE code = ?", String.class, countryCode.toUpperCase());
        if (currency.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown country");
        if (rank(planKey) == 0 && !START.equals(planKey)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown plan");
        }
        jdbc.update("INSERT INTO plan_prices (plan_key, country_code, monthly_price, currency) VALUES (?, ?, ?, ?) "
                + "ON CONFLICT (plan_key, country_code) DO UPDATE SET monthly_price = EXCLUDED.monthly_price, "
                + "currency = EXCLUDED.currency", planKey, countryCode.toUpperCase(), price, currency.get(0));
        audit(actor, "plan.price", planKey + "/" + countryCode.toUpperCase(), price.toPlainString());
    }

    @Transactional
    public void setFeaturePlan(String featureKey, String minPlan, String actor) {
        int rows = jdbc.update("UPDATE plan_features SET min_plan = ? WHERE feature_key = ? "
                + "AND EXISTS (SELECT 1 FROM subscription_plans WHERE plan_key = ?)", minPlan, featureKey, minPlan);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown feature or plan");
        audit(actor, "plan.feature", featureKey, minPlan);
    }

    void audit(String actor, String action, String target, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, ?, 'plan', ?, ?)", actor, action, target, detail);
        } catch (Exception e) {
            log.warn("Could not write audit row for {} {}: {}", action, target, e.toString());
        }
    }
}

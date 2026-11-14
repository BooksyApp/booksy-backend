package com.booksy.subscription.service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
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

import com.booksy.subscription.api.FoundingOfferApi;

/**
 * The founding-salon offer: the first N salons per country (default 100) get Pro free for
 * six months, then 50% off for twelve. Tracked per salon with its dates; billing is manual,
 * so the discount phase is information for sales and support, not a charge.
 *
 * <p>Seats are counted per country over every membership ever issued, revoked ones included,
 * so a revoked seat is not silently handed to the next signup and seat numbers stay unique.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FoundingService implements FoundingOfferApi {

    static final int FREE_MONTHS = 6;
    static final int DISCOUNT_MONTHS = 12;
    static final int DISCOUNT_PERCENT = 50;
    static final int DEFAULT_CAP = 100;

    private final JdbcTemplate jdbc;
    private final PlanService plans;

    @Override
    @Transactional
    public boolean enrollIfEligible(long businessId, String countryCode) {
        try {
            return enroll(businessId, countryCode, false, null, "system");
        } catch (Exception e) {
            // A founding seat is a bonus; it must never fail the salon's own sign-up.
            log.warn("Founding enrolment failed for business {}: {}", businessId, e.toString());
            return false;
        }
    }

    /** {@code force} lets an admin seat a salon past the cap or past the legacy rule. */
    @Transactional
    public boolean enroll(long businessId, String countryCode, boolean force, String note, String actor) {
        if (countryCode == null || countryCode.isBlank()) return false;
        String country = countryCode.trim().toUpperCase();

        List<String> existing = jdbc.queryForList(
                "SELECT status FROM founding_memberships WHERE business_id = ?", String.class, businessId);
        if (!existing.isEmpty()) return "ACTIVE".equals(existing.get(0));

        if (!force) {
            // Salons that existed at launch already keep Pro for good; branches are not salons.
            Integer excluded = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM businesses b WHERE b.id = ? AND (b.parent_business_id IS NOT NULL "
                    + "OR EXISTS (SELECT 1 FROM business_plan_grants g WHERE g.business_id = b.id AND g.source = 'LEGACY'))",
                    Integer.class, businessId);
            if (excluded != null && excluded > 0) return false;
        }

        // One enrolment at a time per country, or two signups can both take seat 100.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext(?))", "founding:" + country);
        Integer taken = jdbc.queryForObject(
                "SELECT COUNT(*) FROM founding_memberships WHERE country_code = ?", Integer.class, country);
        if (!force && taken != null && taken >= cap()) return false;
        Integer maxSeat = jdbc.queryForObject(
                "SELECT COALESCE(MAX(seat_no), 0) FROM founding_memberships WHERE country_code = ?",
                Integer.class, country);

        LocalDateTime start = LocalDateTime.now();
        LocalDateTime freeUntil = start.plusMonths(FREE_MONTHS);
        LocalDateTime discountUntil = freeUntil.plusMonths(DISCOUNT_MONTHS);
        long grantId = plans.insertGrant(businessId, PlanService.PRO, "FOUNDING", start, freeUntil, null,
                "Founding salon: Pro free for " + FREE_MONTHS + " months", actor);
        jdbc.update("INSERT INTO founding_memberships (business_id, country_code, seat_no, started_at, free_until, "
                + "discount_until, discount_percent, grant_id, note) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                businessId, country, (maxSeat == null ? 0 : maxSeat) + 1, Timestamp.valueOf(start),
                Timestamp.valueOf(freeUntil), Timestamp.valueOf(discountUntil), DISCOUNT_PERCENT, grantId, note);
        log.info("Business {} took founding seat {} in {}", businessId, (maxSeat == null ? 0 : maxSeat) + 1, country);
        return true;
    }

    @Transactional
    public void revoke(long businessId, String actor) {
        List<Long> grant = jdbc.queryForList(
                "SELECT grant_id FROM founding_memberships WHERE business_id = ? AND status = 'ACTIVE'",
                Long.class, businessId);
        if (grant.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No active founding seat");
        jdbc.update("UPDATE founding_memberships SET status = 'REVOKED' WHERE business_id = ?", businessId);
        if (grant.get(0) != null) {
            jdbc.update("UPDATE business_plan_grants SET revoked_at = now() WHERE id = ?", grant.get(0));
        }
        jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                + "VALUES (?, 'founding.revoke', 'business', ?, NULL)", actor, String.valueOf(businessId));
    }

    public int cap() {
        List<String> v = jdbc.queryForList(
                "SELECT value FROM platform_settings WHERE key = 'founding.max_per_country'", String.class);
        try {
            return v.isEmpty() ? DEFAULT_CAP : Integer.parseInt(v.get(0).trim());
        } catch (NumberFormatException e) {
            return DEFAULT_CAP;
        }
    }

    /** What the hub shows a salon, or null when it holds no seat. */
    public Map<String, Object> statusFor(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT country_code, seat_no, started_at, free_until, discount_until, discount_percent, status "
                + "FROM founding_memberships WHERE business_id = ?", businessId);
        if (rows.isEmpty() || !"ACTIVE".equals(rows.get(0).get("status"))) return null;
        Map<String, Object> r = rows.get(0);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime free = ((Timestamp) r.get("free_until")).toLocalDateTime();
        LocalDateTime disc = ((Timestamp) r.get("discount_until")).toLocalDateTime();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("seatNo", r.get("seat_no"));
        out.put("countryCode", r.get("country_code"));
        out.put("startedAt", r.get("started_at"));
        out.put("freeUntil", r.get("free_until"));
        out.put("discountUntil", r.get("discount_until"));
        out.put("discountPercent", r.get("discount_percent"));
        out.put("phase", now.isBefore(free) ? "FREE" : now.isBefore(disc) ? "DISCOUNT" : "ENDED");
        return out;
    }

    /** Admin: who holds seats, and how many are left per country. */
    public Map<String, Object> adminOverview(String country) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cap", cap());
        out.put("perCountry", jdbc.queryForList(
                "SELECT country_code, COUNT(*) FILTER (WHERE status = 'ACTIVE') AS active, COUNT(*) AS issued "
                + "FROM founding_memberships GROUP BY country_code ORDER BY country_code"));
        String sql = "SELECT f.business_id, b.name, f.country_code, f.seat_no, f.started_at, f.free_until, "
                + "f.discount_until, f.discount_percent, f.status, f.note FROM founding_memberships f "
                + "JOIN businesses b ON b.id = f.business_id";
        out.put("members", country == null || country.isBlank()
                ? jdbc.queryForList(sql + " ORDER BY f.country_code, f.seat_no")
                : jdbc.queryForList(sql + " WHERE f.country_code = ? ORDER BY f.seat_no", country.toUpperCase()));
        return out;
    }
}

package com.booksy.subscription.controller;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.subscription.service.FoundingService;
import com.booksy.subscription.service.PlanService;

/**
 * Back-office view of plans, prices, feature gating, founding seats and entitlements.
 * Billing is manual, so everything here is what support edits by hand.
 */
@RestController
@RequestMapping("/api/admin/billing")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminBillingController {

    private final PlanService plans;
    private final FoundingService founding;
    private final JdbcTemplate jdbc;

    @GetMapping("/catalog")
    public Map<String, Object> catalog() {
        return plans.adminCatalog();
    }

    @PutMapping("/plans/{planKey}/prices/{country}")
    public ResponseEntity<Void> setPrice(Authentication auth, @PathVariable String planKey,
                                         @PathVariable String country, @RequestBody Map<String, Object> body) {
        Object raw = body.get("monthlyPrice");
        if (raw == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "monthlyPrice is required");
        BigDecimal price;
        try {
            price = new BigDecimal(String.valueOf(raw));
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "monthlyPrice must be a number");
        }
        plans.setPrice(planKey, country, price, actor(auth));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/features/{featureKey}")
    public ResponseEntity<Void> setFeature(Authentication auth, @PathVariable String featureKey,
                                           @RequestBody Map<String, Object> body) {
        plans.setFeaturePlan(featureKey, String.valueOf(body.get("minPlan")), actor(auth));
        return ResponseEntity.noContent().build();
    }

    // ----- founding -----

    @GetMapping("/founding")
    public Map<String, Object> foundingOverview(@RequestParam(required = false) String country) {
        return founding.adminOverview(country);
    }

    @PostMapping("/founding/{businessId}")
    public Map<String, Object> enroll(Authentication auth, @PathVariable long businessId,
                                      @RequestBody(required = false) Map<String, Object> body) {
        List<String> country = jdbc.queryForList(
                "SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
        if (country.isEmpty() || country.get(0) == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The salon has no country yet");
        }
        boolean force = body != null && Boolean.TRUE.equals(body.get("force"));
        String note = body == null || body.get("note") == null ? null : String.valueOf(body.get("note"));
        boolean seated = founding.enroll(businessId, country.get(0), force, note, actor(auth));
        if (!seated) throw new ResponseStatusException(HttpStatus.CONFLICT,
                "No founding seat: the country is full, or the salon is a launch-day salon / branch (use force)");
        return founding.statusFor(businessId);
    }

    @DeleteMapping("/founding/{businessId}")
    public ResponseEntity<Void> revoke(Authentication auth, @PathVariable long businessId) {
        founding.revoke(businessId, actor(auth));
        return ResponseEntity.noContent().build();
    }

    // ----- one salon -----

    @GetMapping("/businesses/{businessId}")
    public Map<String, Object> business(@PathVariable long businessId) {
        Map<String, Object> out = new LinkedHashMap<>(plans.overview(businessId));
        out.put("founding", founding.statusFor(businessId));
        out.put("grants", plans.grantsFor(businessId));
        out.put("referral", jdbc.queryForList(
                "SELECT r.id, r.referrer_business_id, r.referred_business_id, r.status, r.rewarded_at "
                + "FROM salon_referrals r WHERE r.referrer_business_id = ? OR r.referred_business_id = ? "
                + "ORDER BY r.id DESC", businessId, businessId));
        return out;
    }

    /** A manual entitlement: an agreed extension, a pilot, a correction. */
    @PostMapping("/businesses/{businessId}/grants")
    public Map<String, Object> grant(Authentication auth, @PathVariable long businessId,
                                     @RequestBody Map<String, Object> body) {
        String planKey = body.get("planKey") == null ? PlanService.PRO : String.valueOf(body.get("planKey"));
        int days = body.get("days") == null ? 30 : Integer.parseInt(String.valueOf(body.get("days")));
        if (days <= 0 || days > 3650) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be 1-3650");
        LocalDateTime now = LocalDateTime.now();
        long id = plans.insertGrant(businessId, planKey, "ADMIN", now, now.plusDays(days), null,
                body.get("note") == null ? null : String.valueOf(body.get("note")), actor(auth));
        return Map.of("id", id);
    }

    @DeleteMapping("/businesses/{businessId}/grants/{grantId}")
    public ResponseEntity<Void> revokeGrant(@PathVariable long businessId, @PathVariable long grantId) {
        plans.revokeGrant(businessId, grantId);
        return ResponseEntity.noContent().build();
    }

    // ----- acquisition + referral reporting -----

    @GetMapping("/acquisition")
    public List<Map<String, Object>> acquisition() {
        return jdbc.queryForList(
                "SELECT COALESCE(acquisition_source, 'unknown') AS source, COUNT(*) AS salons "
                + "FROM businesses WHERE parent_business_id IS NULL GROUP BY 1 ORDER BY salons DESC");
    }

    @GetMapping("/salon-referrals")
    public List<Map<String, Object>> salonReferrals() {
        return jdbc.queryForList(
                "SELECT r.id, r.status, r.code, r.created_at, r.rewarded_at, r.bookings_required, "
                + "r.referrer_business_id, rb.name AS referrer_name, r.referred_business_id, db.name AS referred_name, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = r.referred_business_id "
                + " AND a.status = 'COMPLETED') AS referred_completed "
                + "FROM salon_referrals r JOIN businesses rb ON rb.id = r.referrer_business_id "
                + "JOIN businesses db ON db.id = r.referred_business_id ORDER BY r.id DESC LIMIT 500");
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}

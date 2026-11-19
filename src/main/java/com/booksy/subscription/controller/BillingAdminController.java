package com.booksy.subscription.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.PromotionApi;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.pricing.PricingService;
import com.booksy.subscription.service.BillingCatalogService;
import com.booksy.subscription.service.BillingOverviewService;
import com.booksy.subscription.service.BillingPlanService;
import com.booksy.subscription.service.CommissionStatementService;

/**
 * Ops admin, Billing area: per-country plans, promotion packages, message packs and commission %,
 * the grace period, and the per-salon billing list. ADMIN only (SecurityConfig gates /api/admin/**
 * and every method carries the check as well). Every write is audited.
 */
@RestController
@RequestMapping("/api/admin/billing")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class BillingAdminController {

    private final BillingPlanService plans;
    private final BillingCatalogService catalog;
    private final BillingOverviewService overview;
    private final CommissionStatementService commissions;
    private final PricingService pricing;
    private final PromotionApi promotions;
    private final JdbcTemplate jdbc;

    // ----- plans -----

    @GetMapping("/plans")
    public List<Map<String, Object>> plans(@RequestParam(required = false) String country) {
        return plans.adminList(country);
    }

    @PostMapping("/plans")
    public Map<String, Object> createPlan(Authentication auth, @RequestBody Map<String, Object> body) {
        Map<String, Object> out = plans.create(body);
        audit(auth, "billing.plan.create", "plan", String.valueOf(out.get("id")), body.get("planKey") + " " + body.get("country"));
        return out;
    }

    @PutMapping("/plans/{id}")
    public Map<String, Object> updatePlan(Authentication auth, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
        Map<String, Object> out = plans.update(id, body);
        audit(auth, "billing.plan.update", "plan", id.toString(), null);
        return out;
    }

    /** Re-run the provider sync (idempotent). */
    @PostMapping("/plans/{id}/sync")
    public Map<String, Object> syncPlan(Authentication auth, @PathVariable UUID id) {
        Map<String, Object> out = plans.syncAndView(id);
        audit(auth, "billing.plan.sync", "plan", id.toString(), null);
        return out;
    }

    // ----- promotion packages -----

    @GetMapping("/promotion-packages")
    public List<Map<String, Object>> promotionPackages(@RequestParam(required = false) String country) {
        return catalog.promotionPackages(country);
    }

    @PostMapping("/promotion-packages")
    public Map<String, Object> createPromotionPackage(Authentication auth, @RequestBody Map<String, Object> body) {
        Map<String, Object> out = catalog.createPromotionPackage(body);
        audit(auth, "billing.promopackage.create", "promotion_package", String.valueOf(out.get("id")), null);
        return out;
    }

    @PutMapping("/promotion-packages/{id}")
    public Map<String, Object> updatePromotionPackage(Authentication auth, @PathVariable UUID id,
                                                      @RequestBody Map<String, Object> body) {
        Map<String, Object> out = catalog.updatePromotionPackage(id, body);
        audit(auth, "billing.promopackage.update", "promotion_package", id.toString(), null);
        return out;
    }

    // ----- message packs -----

    @GetMapping("/message-packs")
    public List<Map<String, Object>> messagePacks(@RequestParam(required = false) String country) {
        return catalog.messagePacks(country);
    }

    @PostMapping("/message-packs")
    public Map<String, Object> createMessagePack(Authentication auth, @RequestBody Map<String, Object> body) {
        Map<String, Object> out = catalog.createMessagePack(body);
        audit(auth, "billing.messagepack.create", "message_pack", String.valueOf(out.get("id")), null);
        return out;
    }

    @PutMapping("/message-packs/{id}")
    public Map<String, Object> updateMessagePack(Authentication auth, @PathVariable UUID id,
                                                 @RequestBody Map<String, Object> body) {
        Map<String, Object> out = catalog.updateMessagePack(id, body);
        audit(auth, "billing.messagepack.update", "message_pack", id.toString(), null);
        return out;
    }

    // ----- commission % and statements -----

    @GetMapping("/commission")
    public Map<String, BigDecimal> commission() {
        return pricing.commissionByCountry();
    }

    @PutMapping("/commission/{country}")
    public Map<String, Object> setCommission(Authentication auth, @PathVariable String country,
                                             @RequestBody Map<String, Object> body) {
        BigDecimal pct;
        try {
            pct = new BigDecimal(String.valueOf(body.get("pct")));
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "pct must be a number 0..100");
        }
        pricing.saveCommission(actor(auth), country, pct);
        audit(auth, "billing.commission.set", "country", country.toUpperCase(), pct.toPlainString());
        return Map.of("country", country.toUpperCase(), "pct", pct);
    }

    @GetMapping("/commissions")
    public List<Map<String, Object>> commissionStatements(@RequestParam(required = false) String month,
                                                          @RequestParam(required = false) String country) {
        return overview.adminCommissions(month, country);
    }

    // ----- settings -----

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return Map.of("graceDays", graceDays());
    }

    @PutMapping("/settings")
    public Map<String, Object> saveSettings(Authentication auth, @RequestBody Map<String, Object> body) {
        int days;
        try {
            days = Integer.parseInt(String.valueOf(body.get("graceDays")));
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "graceDays must be a whole number 0..60");
        }
        if (days < 0 || days > 60) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "graceDays must be 0..60");
        jdbc.update("INSERT INTO platform_settings (key, value, updated_by) VALUES ('billing.grace_days', ?, ?) "
                + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now(), updated_by = EXCLUDED.updated_by",
                String.valueOf(days), actor(auth));
        audit(auth, "billing.settings.update", "settings", "billing.grace_days", String.valueOf(days));
        return Map.of("graceDays", days);
    }

    private int graceDays() {
        List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = 'billing.grace_days'", String.class);
        try {
            return v.isEmpty() ? 7 : Integer.parseInt(v.get(0).trim());
        } catch (NumberFormatException e) {
            return 7;
        }
    }

    // ----- salons and totals -----

    @GetMapping("/salons")
    public List<Map<String, Object>> salons(@RequestParam(required = false) String country,
                                            @RequestParam(required = false) String status,
                                            @RequestParam(required = false) String q,
                                            @RequestParam(defaultValue = "200") int limit) {
        return overview.adminSalons(country, status, q, limit);
    }

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        return overview.adminSummary();
    }

    /** Manual month run (idempotent): lets ops bill a month without waiting for the job. */
    @PostMapping("/commissions/run")
    public Map<String, Object> runCommissions(Authentication auth, @RequestBody Map<String, Object> body) {
        java.time.YearMonth month;
        try {
            month = java.time.YearMonth.parse(String.valueOf(body.get("month")));
        } catch (java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month must be YYYY-MM");
        }
        if (!month.isBefore(java.time.YearMonth.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only a finished month can be run");
        }
        var r = commissions.runForMonth(month);
        audit(auth, "billing.commission.run", "month", month.toString(), r.statementsCreated() + " created");
        return Map.of("created", r.statementsCreated(), "invoiced", r.invoiced());
    }

    // ----- free promotion grant -----

    @PostMapping("/salons/{id}/promotion-grant")
    public ResponseEntity<Void> grantPromotion(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                               @RequestBody Map<String, Object> body) {
        int days;
        try {
            days = Integer.parseInt(String.valueOf(body.getOrDefault("days", 30)));
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days must be a whole number");
        }
        String note = body.get("note") == null ? null : String.valueOf(body.get("note"));
        promotions.grantFreePromotion(id, days, actor(auth), note);
        audit(auth, "billing.promotion.grant", "business", String.valueOf(id), days + " days " + (note == null ? "" : note));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/salons/{id}/promotion-grant")
    public ResponseEntity<Void> revokePromotion(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        promotions.revokeFreePromotion(id);
        audit(auth, "billing.promotion.revoke", "business", String.valueOf(id), null);
        return ResponseEntity.noContent().build();
    }

    private void audit(Authentication auth, String action, String type, String target, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?,?,?,?,?)",
                    actor(auth), action, type, target, detail);
        } catch (Exception ignored) {
            // an audit failure must never block the change it describes
        }
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}

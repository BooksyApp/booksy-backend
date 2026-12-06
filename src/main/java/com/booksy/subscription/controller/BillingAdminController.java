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
import com.booksy.platform.payments.billing.TestProviderFx;
import com.booksy.platform.pricing.PricingService;
import com.booksy.platform.pricing.SalonPriceOverrides;
import com.booksy.subscription.service.BillingCatalogService;
import com.booksy.subscription.service.BillingOverviewService;
import com.booksy.subscription.service.BillingPlanService;
import com.booksy.subscription.service.CommissionStatementService;
import com.booksy.subscription.service.CustomChargeService;
import com.booksy.subscription.service.SalonPricingAdminService;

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
    private final SalonPricingAdminService salonPricing;
    private final CustomChargeService customCharges;
    private final TestProviderFx fx;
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

    @DeleteMapping("/promotion-packages/{id}")
    public Map<String, Object> deletePromotionPackage(Authentication auth, @PathVariable UUID id) {
        Map<String, Object> gone = catalog.deletePromotionPackage(id);
        audit(auth, "billing.promopackage.delete", "promotion_package", id.toString(),
                gone.get("nameAz") + " | " + gone.get("days") + " days | " + gone.get("price") + " "
                        + gone.get("currency") + " | " + gone.get("country"));
        return Map.of("deleted", true, "id", id.toString());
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
        return settingsView();
    }

    private Map<String, Object> settingsView() {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("graceDays", graceDays());
        // Test-provider only: Stripe cannot bill AZN, so the Stripe provider converts at this rate.
        m.put("aznEurRate", fx.aznToEur());
        return m;
    }

    @PutMapping("/settings")
    public Map<String, Object> saveSettings(Authentication auth, @RequestBody Map<String, Object> body) {
        if (body.containsKey("graceDays")) {
            int days;
            try {
                days = Integer.parseInt(String.valueOf(body.get("graceDays")));
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "graceDays must be a whole number 0..60");
            }
            if (days < 0 || days > 60) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "graceDays must be 0..60");
            saveSetting("billing.grace_days", String.valueOf(days), auth);
            audit(auth, "billing.settings.update", "settings", "billing.grace_days", String.valueOf(days));
        }
        if (body.containsKey("aznEurRate")) {
            BigDecimal rate;
            try {
                rate = new BigDecimal(String.valueOf(body.get("aznEurRate"))).setScale(4, java.math.RoundingMode.HALF_UP);
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "aznEurRate must be a number");
            }
            if (rate.compareTo(new BigDecimal("0.01")) < 0 || rate.compareTo(new BigDecimal("100")) > 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "aznEurRate must be between 0.01 and 100");
            BigDecimal old = fx.aznToEur();
            saveSetting(TestProviderFx.KEY, rate.toPlainString(), auth);
            audit(auth, "billing.fxrate.update", "settings", TestProviderFx.KEY,
                    (old == null ? "unset" : old.toPlainString()) + " -> " + rate.toPlainString() + " (test provider only)");
        }
        return settingsView();
    }

    private void saveSetting(String key, String value, Authentication auth) {
        jdbc.update("INSERT INTO platform_settings (key, value, updated_by) VALUES (?, ?, ?) "
                + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now(), updated_by = EXCLUDED.updated_by",
                key, value, actor(auth));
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

    // ----- per-salon prices and one-off charges -----

    /** Prices this salon pays: country default, its override, and what the provider will bill. */
    @GetMapping("/salons/{id}/pricing")
    public Map<String, Object> salonPricing(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(salonPricing.pricing(id));
        out.put("charges", customCharges.listForSalon(id));
        return out;
    }

    /**
     * Body: kind (PLAN | PROMO_PACKAGE | MESSAGE_PACK), refId (catalogue row), amount, currency, and for a
     * plan applyMode NOW | NEXT_PERIOD (how a live subscription picks up the new amount).
     */
    @PutMapping("/salons/{id}/pricing")
    public Map<String, Object> setSalonPrice(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                             @RequestBody Map<String, Object> body) {
        return changePrice(auth, id, body, true);
    }

    /** Back to the country default. Same body as PUT without amount/currency. */
    @PostMapping("/salons/{id}/pricing/clear")
    public Map<String, Object> clearSalonPrice(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                               @RequestBody Map<String, Object> body) {
        return changePrice(auth, id, body, false);
    }

    private Map<String, Object> changePrice(Authentication auth, long id, Map<String, Object> body, boolean set) {
        SalonPriceOverrides.Kind kind;
        UUID ref;
        try {
            kind = SalonPriceOverrides.Kind.valueOf(String.valueOf(body.get("kind")).toUpperCase());
            ref = UUID.fromString(String.valueOf(body.get("refId")));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "kind and refId are required");
        }
        BigDecimal amount = null;
        String currency = null;
        if (set) {
            try {
                amount = new BigDecimal(String.valueOf(body.get("amount")));
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be a number");
            }
            currency = body.get("currency") == null ? null : String.valueOf(body.get("currency"));
        }
        boolean applyNow = "NOW".equalsIgnoreCase(String.valueOf(body.getOrDefault("applyMode", "NEXT_PERIOD")));
        Map<String, Object> r = salonPricing.setOverride(id, kind, ref, amount, currency, applyNow, actor(auth));
        audit(auth, set ? "billing.price.set" : "billing.price.clear", "business", String.valueOf(id),
                r.get("detail") + (kind == SalonPriceOverrides.Kind.PLAN ? " mode=" + (applyNow ? "NOW" : "NEXT_PERIOD") : ""));
        return Map.of("subscription", r.get("subscription"));
    }

    @PostMapping("/salons/{id}/charges")
    public Map<String, Object> createCharge(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                            @RequestBody Map<String, Object> body) {
        BigDecimal amount;
        try {
            amount = new BigDecimal(String.valueOf(body.get("amount")));
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be a number");
        }
        Integer days = null;
        if (body.get("promotionDays") != null && !String.valueOf(body.get("promotionDays")).isBlank()) {
            try {
                days = Integer.parseInt(String.valueOf(body.get("promotionDays")));
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "promotionDays must be a whole number");
            }
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>(customCharges.create(id,
                body.get("description") == null ? null : String.valueOf(body.get("description")),
                amount, body.get("currency") == null ? null : String.valueOf(body.get("currency")), days, actor(auth)));
        audit(auth, "billing.charge.create", "business", String.valueOf(id),
                out.get("description") + " " + out.get("amount") + " " + out.get("currency")
                        + (days == null ? "" : " +" + days + "d promotion"));
        if (Boolean.parseBoolean(String.valueOf(body.get("sendEmail")))) {
            boolean sent = customCharges.email(id, UUID.fromString((String) out.get("id")));
            out.put("emailed", sent);
            audit(auth, "billing.charge.email", "business", String.valueOf(id), String.valueOf(out.get("id")));
        }
        return out;
    }

    @PostMapping("/salons/{id}/charges/{chargeId}/cancel")
    public ResponseEntity<Void> cancelCharge(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                             @PathVariable UUID chargeId) {
        if (!customCharges.cancel(id, chargeId)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No pending charge");
        audit(auth, "billing.charge.cancel", "business", String.valueOf(id), chargeId.toString());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/salons/{id}/charges/{chargeId}/email")
    public Map<String, Object> emailCharge(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                           @PathVariable UUID chargeId) {
        boolean sent = customCharges.email(id, chargeId);
        audit(auth, "billing.charge.email", "business", String.valueOf(id), chargeId.toString());
        return Map.of("emailed", sent);
    }

    /** A fresh payment link (Checkout, amount inline) to copy and send by hand. */
    @PostMapping("/salons/{id}/charges/{chargeId}/link")
    public Map<String, Object> chargeLink(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                          @PathVariable UUID chargeId) {
        Map<String, Object> out = customCharges.startPayment(id, chargeId, null, null);
        audit(auth, "billing.charge.link", "business", String.valueOf(id), chargeId.toString());
        return out;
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

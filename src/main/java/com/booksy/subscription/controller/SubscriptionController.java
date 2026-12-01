package com.booksy.subscription.controller;

import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.platform.payments.billing.BillingProviderException;
import com.booksy.platform.web.RedirectUrlValidator;
import com.booksy.subscription.dto.SubscriptionCheckoutRequest;
import com.booksy.subscription.dto.SubscriptionStatusDto;
import com.booksy.subscription.service.BillingInvoiceService;
import com.booksy.subscription.service.BillingOverviewService;
import com.booksy.subscription.service.BillingPlanService;
import com.booksy.subscription.service.CommissionStatementService;
import com.booksy.subscription.service.CustomChargeService;
import com.booksy.subscription.service.MessagePackService;
import com.booksy.subscription.service.SubscriptionService;
import com.booksy.subscription.service.SubscriptionWebhookService;

/**
 * Salon billing, hub side: plan, invoices, commission statements and message packs for the
 * caller's own salon, plus the (public, signature-verified) billing webhook.
 *
 * <p>Everything under {@code /api/businesses/{businessId}/billing} is owner-only and scoped to the
 * caller's salon by the tenant filter ({@code TenantAuthorizationFilter}); the salon always comes
 * from the path the filter verified, never from a body field.
 */
@RestController
@RequiredArgsConstructor
@IdsOut(PublicIdKind.BUSINESS)
public class SubscriptionController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.OnlinePaymentsGate onlinePayments;


    private void requireOnlinePayments() {
        if (onlinePayments == null || !onlinePayments.isLive()) {
            throw com.booksy.platform.features.OnlinePaymentsGate.disabled();
        }
    }

    private final SubscriptionService subscriptionService;
    private final SubscriptionWebhookService subscriptionWebhook;
    private final BillingOverviewService overview;
    private final BillingInvoiceService invoices;
    private final BillingPlanService plans;
    private final CommissionStatementService commissions;
    private final MessagePackService messagePacks;
    private final CustomChargeService customCharges;
    private final RedirectUrlValidator redirectUrls;
    private final JdbcTemplate jdbc;

    /** Legacy: the plan keys on sale. The hub now reads plans from the billing overview. */
    @GetMapping("/api/subscriptions/plans")
    public List<String> plans() {
        return jdbc.queryForList("SELECT DISTINCT plan_key FROM billing_plans WHERE active ORDER BY plan_key", String.class);
    }

    @GetMapping("/api/businesses/{businessId}/subscription")
    public SubscriptionStatusDto getStatus(@PathVariable Long businessId) {
        return subscriptionService.getStatus(businessId);
    }

    /** Legacy checkout by plan key; resolves the key within the salon's own country. */
    @PostMapping("/api/businesses/{businessId}/subscription/checkout")
    public Map<String, Object> createCheckout(@PathVariable Long businessId,
                                              @RequestBody SubscriptionCheckoutRequest body) {
        requireOnlinePayments();   // legacy path only sells paid plans
        List<String> ids = jdbc.queryForList(
                "SELECT p.public_id::text FROM billing_plans p JOIN businesses b ON b.country_code = p.country_code "
                + "WHERE b.id = ? AND p.plan_key = ? AND p.active", String.class, businessId, body.planKey());
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown or unavailable plan");
        return subscriptionService.choosePlan(businessId, UUID.fromString(ids.get(0)),
                redirectUrls.sanitizeForHub(body.successUrl()), redirectUrls.sanitizeForHub(body.cancelUrl()));
    }

    // ----- billing page -----

    @GetMapping("/api/businesses/{businessId}/billing")
    public Map<String, Object> billing(@PathVariable Long businessId) {
        return overview.hubOverview(businessId);
    }

    /** Choose, upgrade or downgrade. Returns {action: CHECKOUT|CHANGED|FREE_ACTIVATED|CANCEL_SCHEDULED}. */
    @PostMapping("/api/businesses/{businessId}/billing/subscription")
    public Map<String, Object> choose(@PathVariable Long businessId, @RequestBody Map<String, Object> body) {
        if (subscriptionService.isPaidChoice(businessId, uuid(body.get("planId")))) requireOnlinePayments();
        return subscriptionService.choosePlan(businessId, uuid(body.get("planId")),
                redirectUrls.sanitizeForHub(str(body.get("successUrl"))), redirectUrls.sanitizeForHub(str(body.get("cancelUrl"))));
    }

    @PostMapping("/api/businesses/{businessId}/billing/subscription/cancel")
    public ResponseEntity<Void> cancel(@PathVariable Long businessId) {
        subscriptionService.cancel(businessId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/businesses/{businessId}/billing/subscription/resume")
    public ResponseEntity<Void> resume(@PathVariable Long businessId) {
        subscriptionService.resume(businessId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/businesses/{businessId}/billing/invoices")
    public List<Map<String, Object>> invoices(@PathVariable Long businessId) {
        return invoices.list(businessId);
    }

    // ----- commission statements -----

    /** Past statements plus this month's accrual so far. */
    @GetMapping("/api/businesses/{businessId}/billing/commissions")
    public Map<String, Object> commissions(@PathVariable Long businessId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("currentMonth", commissions.accrual(businessId, YearMonth.now(java.time.ZoneId.of("Asia/Baku"))));
        out.put("statements", commissions.statements(businessId));
        return out;
    }

    @GetMapping("/api/businesses/{businessId}/billing/commissions/{month}")
    public Map<String, Object> commission(@PathVariable Long businessId, @PathVariable String month) {
        YearMonth m;
        try {
            m = YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "month must be YYYY-MM");
        }
        Map<String, Object> st = commissions.statement(businessId, m);
        if (st == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No statement for that month");
        return st;
    }

    // ----- message packs -----

    @GetMapping("/api/businesses/{businessId}/billing/messages")
    public Map<String, Object> messages(@PathVariable Long businessId) {
        String country = jdbc.queryForObject("SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("balances", messagePacks.balances(businessId));
        out.put("packs", messagePacks.packsForSalon(businessId, country));
        out.put("purchases", messagePacks.purchases(businessId));
        return out;
    }

    @PostMapping("/api/businesses/{businessId}/billing/messages/purchase")
    public Map<String, Object> purchase(@PathVariable Long businessId, @RequestBody Map<String, Object> body) {
        requireOnlinePayments();
        return messagePacks.startPurchase(businessId, uuid(body.get("packId")),
                redirectUrls.sanitizeForHub(str(body.get("successUrl"))), redirectUrls.sanitizeForHub(str(body.get("cancelUrl"))));
    }

    // ----- custom charges raised by ops ("Ödənilməli") -----

    @GetMapping("/api/businesses/{businessId}/billing/charges")
    public List<Map<String, Object>> charges(@PathVariable Long businessId) {
        return customCharges.pendingForSalon(businessId);
    }

    /** Pay one pending charge of this salon; a charge of another salon is a 404. */
    @PostMapping("/api/businesses/{businessId}/billing/charges/{chargeId}/pay")
    public Map<String, Object> payCharge(@PathVariable Long businessId, @PathVariable String chargeId,
                                         @RequestBody(required = false) Map<String, Object> body) {
        requireOnlinePayments();
        Map<String, Object> b = body == null ? Map.of() : body;
        return customCharges.startPayment(businessId, uuid(chargeId),
                str(b.get("successUrl")), str(b.get("cancelUrl")));
    }

    // ----- webhook -----

    @PostMapping("/api/subscriptions/webhook")
    public ResponseEntity<String> handleWebhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader) {
        BillingEvent event;
        try {
            event = subscriptionWebhook.verify(payload, sigHeader);
        } catch (BillingProviderException e) {
            return ResponseEntity.status(400).body("Invalid signature");
        }
        return ResponseEntity.ok(subscriptionWebhook.process(event));
    }

    private static UUID uuid(Object v) {
        try {
            return UUID.fromString(String.valueOf(v));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A valid id is required");
        }
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}

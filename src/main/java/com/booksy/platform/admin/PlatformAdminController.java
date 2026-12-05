package com.booksy.platform.admin;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The platform back office.
 *
 * ADMIN only, twice over: SecurityConfig gates the whole /api/admin/** prefix, and every
 * method carries the check as well. Two locks on the one surface in this system that can
 * read across tenants is not paranoia — a routing mistake in one file should not be
 * enough to expose every salon's books.
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class PlatformAdminController {

    /** UUID phase 2: ids inside Map bodies arrive as public UUIDs. */
    @org.springframework.beans.factory.annotation.Autowired
    private com.booksy.platform.ids.api.PublicIds publicIds;


    private final PlatformAdminService admin;
    private final PlatformInsightsService insights;
    private final PlatformSupportService support;
    private final PlatformOperationsService ops;
    private final PlatformRiskService risk;
    private final PlatformBroadcastService broadcast;
    private final FeatureFlagService flags;
    private final AbuseCaseService cases;
    private final PlatformPaymentsService payments;   // #110
    private final com.booksy.booking.api.BookingRefs bookingRefs;
    private final com.booksy.platform.audit.AuditLogService salonActivity;
    private final PlatformMediaService media;
    private final PlatformTrustService trust;
    private final AdminListsService lists;

    // ----- abuse cases: suspicion to decision -----

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @GetMapping("/cases")
    public List<Map<String, Object>> cases(@RequestParam(required = false) String status,
                                           @RequestParam(required = false) String subjectType) {
        return cases.cases(status, subjectType);
    }

    /** One case with its timeline, its subject, and everything else opened about them. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @GetMapping("/cases/{id}")
    public Map<String, Object> caseDetail(@PathVariable @IdOf(PublicIdKind.ABUSE_CASE) long id) {
        return cases.caseDetail(id);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @PostMapping("/cases")
    public Map<String, Object> openCase(Authentication auth, @RequestBody Map<String, Object> body) {
        return cases.open(actor(auth), str(body.get("subjectType")), str(body.get("subjectId")),
                str(body.get("signal")), str(body.get("summary")), str(body.get("severity")));
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @PostMapping("/cases/{id}/assign")
    public ResponseEntity<Void> assignCase(Authentication auth, @PathVariable @IdOf(PublicIdKind.ABUSE_CASE) long id,
                                           @RequestBody Map<String, Object> body) {
        cases.assign(actor(auth), id, str(body.get("assignee")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @PostMapping("/cases/{id}/notes")
    public ResponseEntity<Void> commentOnCase(Authentication auth, @PathVariable @IdOf(PublicIdKind.ABUSE_CASE) long id,
                                              @RequestBody Map<String, Object> body) {
        cases.comment(actor(auth), id, str(body.get("text")));
        return ResponseEntity.noContent().build();
    }

    /** Closing it. A dismissal needs its reason as much as a confirmation does. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @PostMapping("/cases/{id}/resolve")
    public ResponseEntity<Void> resolveCase(Authentication auth, @PathVariable @IdOf(PublicIdKind.ABUSE_CASE) long id,
                                            @RequestBody Map<String, Object> body) {
        cases.resolve(actor(auth), id, Boolean.TRUE.equals(body.get("confirmed")), str(body.get("resolution")));
        return ResponseEntity.noContent().build();
    }

    /** Take back the points paid for a signup that was not real. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @PostMapping("/cases/{id}/clawback-referral")
    public Map<String, Object> clawBackReferral(Authentication auth, @PathVariable @IdOf(PublicIdKind.ABUSE_CASE) long id,
                                                @RequestBody Map<String, Object> body) {
        return cases.clawBackReferral(actor(auth), id, com.booksy.platform.ids.api.IdRefs.toId(publicIds, com.booksy.platform.ids.api.PublicIdKind.PLATFORM_REFERRAL, body.get("referralId")));
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE)
    @PostMapping("/cases/{id}/block-account")
    public ResponseEntity<Void> blockAccount(Authentication auth, @PathVariable @IdOf(PublicIdKind.ABUSE_CASE) long id,
                                             @RequestBody Map<String, Object> body) {
        cases.blockAccount(actor(auth), id, com.booksy.platform.ids.api.IdRefs.toId(publicIds, com.booksy.platform.ids.api.PublicIdKind.USER, body.get("userId")),
                str(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    // ----- blocklist, verification, payouts, live -----

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BLOCKLIST_ENTRY)
    @GetMapping("/blocklist")
    public List<Map<String, Object>> blocklist() {
        return trust.blocklist();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BLOCKLIST_ENTRY)
    @PostMapping("/blocklist")
    public ResponseEntity<Void> block(Authentication auth, @RequestBody Map<String, Object> body) {
        trust.block(actor(auth), str(body.get("kind")), str(body.get("value")), str(body.get("reason")),
                com.booksy.platform.ids.api.IdRefs.toId(publicIds, com.booksy.platform.ids.api.PublicIdKind.ABUSE_CASE, body.get("caseId")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BLOCKLIST_ENTRY)
    @DeleteMapping("/blocklist/{id}")
    public ResponseEntity<Void> unblock(Authentication auth, @PathVariable @IdOf(PublicIdKind.BLOCKLIST_ENTRY) long id) {
        trust.unblock(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @GetMapping("/verification")
    public List<Map<String, Object>> verificationQueue(@RequestParam(required = false) String status) {
        return trust.verificationQueue(status);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/verification")
    public ResponseEntity<Void> setVerification(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                                @RequestBody Map<String, Object> body) {
        trust.setVerification(actor(auth), id, str(body.get("status")), str(body.get("notes")));
        return ResponseEntity.noContent().build();
    }

    /** What the salons owe their own staff — three tables nothing has ever shown. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.PAYOUT_BATCH)
    @GetMapping("/payouts")
    public Map<String, Object> payouts(@RequestParam(required = false) String from,
                                       @RequestParam(required = false) String to) {
        return trust.payouts(from, to);
    }

    /** Today, across the whole platform. The page you leave open. */
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "busiestToday", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/live")
    public Map<String, Object> live() {
        return trust.live();
    }

    // ----- risk, reach, and rollout -----

    /** Signals worth a person's attention. Nothing here accuses anyone of anything. */
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, keys = {@com.booksy.platform.ids.api.IdsOut.Key(name = "referrerId", kind = com.booksy.platform.ids.api.PublicIdKind.USER), @com.booksy.platform.ids.api.IdsOut.Key(name = "referredId", kind = com.booksy.platform.ids.api.PublicIdKind.USER)}, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "refundHeavy", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/risk")
    public Map<String, Object> risk() {
        return risk.signals();
    }

    @GetMapping("/broadcast/audiences")
    public List<Map<String, Object>> audiences(@RequestParam(required = false) String country) {
        return broadcast.audiences(country);
    }

    @PostMapping("/broadcast")
    public Map<String, Object> sendBroadcast(Authentication auth, @RequestBody Map<String, Object> body) {
        return broadcast.send(actor(auth), str(body.get("audience")), str(body.get("country")),
                str(body.get("subject")), str(body.get("body")), Boolean.TRUE.equals(body.get("alsoPush")));
    }

    /** Test send of the composed message to the signed-in admin's own address only (never from the request). 5 per hour. */
    @PostMapping("/broadcast/test")
    public Map<String, Object> sendBroadcastTest(Authentication auth, @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> b = body == null ? Map.of() : body;
        String text = str(b.get("text")) != null ? str(b.get("text")) : str(b.get("body"));
        return broadcast.sendTest(actor(auth), str(b.get("channel")), str(b.get("subject")), text, str(b.get("audience")));
    }

    @GetMapping("/broadcast/test-status")
    public Map<String, Object> broadcastTestStatus() {
        return broadcast.testStatus();
    }

    /**
     * A real session as a real user, for the calls nothing else answers. Audited before
     * the token exists, and never for another administrator.
     */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PostMapping("/users/{id}/impersonate")
    public Map<String, Object> impersonate(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                           @RequestBody Map<String, Object> body) {
        return broadcast.impersonate(actor(auth), id, str(body.get("reason")));   // legacy token: the account's own app
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.FEATURE_FLAG)
    @GetMapping("/flags")
    public List<Map<String, Object>> flags() {
        return flags.all();
    }

    /** What one salon actually gets, and which rule decided it. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.FEATURE_FLAG)
    @GetMapping("/flags/resolve")
    public Map<String, Object> resolveFlags(@RequestParam(required = false) Long businessId) {
        return flags.resolveFor(businessId);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.FEATURE_FLAG)
    @PutMapping("/flags")
    public ResponseEntity<Void> setFlag(Authentication auth, @RequestBody Map<String, Object> body) {
        flags.set(actor(auth), str(body.get("key")), str(body.get("scopeType")), str(body.get("scopeId")),
                Boolean.TRUE.equals(body.get("enabled")), str(body.get("description")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.FEATURE_FLAG)
    @DeleteMapping("/flags/{id}")
    public ResponseEntity<Void> removeFlag(Authentication auth, @PathVariable @IdOf(PublicIdKind.FEATURE_FLAG) long id) {
        flags.remove(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return admin.overview();
    }

    /** Daily bookings, new customers and new salons for the dashboard chart (admin app only). */
    @GetMapping("/trends")
    public Map<String, Object> trends(@RequestParam(required = false) Integer days) {
        return admin.trends(days);
    }

    // ----- countries and currency -----

    @GetMapping("/countries")
    public List<Map<String, Object>> countries() {
        return admin.countries();
    }

    @PostMapping("/countries")
    public Map<String, Object> upsertCountry(@RequestBody Map<String, Object> body) {
        return admin.upsertCountry(body);
    }

    @PutMapping("/countries/{code}/active")
    public ResponseEntity<Void> setCountryActive(Authentication auth, @PathVariable String code,
                                                 @RequestBody Map<String, Object> body) {
        admin.setCountryActive(actor(auth), code, Boolean.TRUE.equals(body.get("active")));
        return ResponseEntity.noContent().build();
    }

    /** Where a map opens for this country. */
    @PutMapping("/countries/{code}/map")
    public ResponseEntity<Void> setCountryMap(Authentication auth, @PathVariable String code,
                                              @RequestBody Map<String, Object> body) {
        admin.setCountryMap(actor(auth), code,
                body.get("lat") == null ? null : Double.parseDouble(String.valueOf(body.get("lat"))),
                body.get("lng") == null ? null : Double.parseDouble(String.valueOf(body.get("lng"))),
                body.get("zoom") == null ? null : Integer.parseInt(String.valueOf(body.get("zoom"))));
        return ResponseEntity.noContent().build();
    }

    // ----- what the apps show -----

    /**
     * #110: every booking with money attached, and what is wrong with it.
     *
     * <p>Read-only on purpose. Fixing a payment from here — marking one paid, forcing a
     * transfer — would be an admin moving money on a hunch; the screen exists to say which
     * salon to chase or which booking to look at in Stripe.
     */
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "rows", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS), @com.booksy.platform.ids.api.IdsOut.Nest(key = "salonsNotOnboarded", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/payments")
    public Map<String, Object> payments(@RequestParam(required = false) String state,
                                        @RequestParam(required = false) String query,
                                        @RequestParam(required = false) Long businessId,
                                        @RequestParam(required = false) String from,
                                        @RequestParam(required = false) String to) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(payments.summary());
        out.put("rows", payments.payments(state, query, businessId, from, to));
        return out;
    }

    /** #141: who is advertising, what they are spending, and what it delivered. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.SALON_PROMOTION)
    @GetMapping("/promotions")
    public List<Map<String, Object>> promotions(@RequestParam(required = false) String status) {
        return payments.promotions(status);
    }

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return admin.settings();
    }

    @PutMapping("/settings")
    public ResponseEntity<Void> saveSettings(Authentication auth, @RequestBody Map<String, Object> body) {
        admin.saveSettings(actor(auth), body);
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS_CATEGORY)
    @GetMapping("/categories")
    public List<Map<String, Object>> categories() {
        return admin.categories();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS_CATEGORY)
    @PostMapping("/categories")
    public ResponseEntity<Void> saveCategory(Authentication auth, @RequestBody Map<String, Object> body) {
        admin.saveCategory(actor(auth), body);
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS_CATEGORY)
    @DeleteMapping("/categories/{id}")
    public ResponseEntity<Void> deleteCategory(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS_CATEGORY) long id) {
        admin.deleteCategory(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    // ----- businesses -----

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @GetMapping("/businesses")
    public List<Map<String, Object>> businesses(@RequestParam(required = false) String query,
                                                @RequestParam(required = false) String country,
                                                @RequestParam(required = false) String status,
                                                @RequestParam(required = false) String cohort) {
        List<Map<String, Object>> rows = admin.businesses(query, country, status, cohort);
        lists.enrichBusinesses(rows);
        return rows;
    }

    /** LR-17 / PO-4: İlk 100 cohort status, seat and go-live date ({status: null} clears). */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/ilk100")
    public ResponseEntity<Void> setIlk100(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                          @RequestBody Map<String, Object> body) {
        Object seat = body.get("seat");
        Integer seatNo;
        try {
            seatNo = seat == null || String.valueOf(seat).isBlank() ? null : Integer.valueOf(String.valueOf(seat).trim());
        } catch (NumberFormatException e) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Seat must be a number");
        }
        admin.setIlk100(actor(auth), id, str(body.get("status")), seatNo, str(body.get("liveAt")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "owners", kind = com.booksy.platform.ids.api.PublicIdKind.USER), @com.booksy.platform.ids.api.IdsOut.Nest(key = "staff", kind = com.booksy.platform.ids.api.PublicIdKind.STAFF)})
    @GetMapping("/businesses/{id}")
    public Map<String, Object> business(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return admin.business(id);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/suspended")
    public ResponseEntity<Void> setSuspended(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                             @RequestBody Map<String, Object> body) {
        admin.setBusinessSuspended(actor(auth), id, Boolean.TRUE.equals(body.get("suspended")),
                body.get("reason") == null ? null : String.valueOf(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    /** FG-W4-11: the salons opted in to marketplace promotion. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @GetMapping("/marketplace")
    public List<Map<String, Object>> marketplace() {
        return admin.promotedSalons();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/marketplace")
    public ResponseEntity<Void> setMarketplace(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                               @RequestBody Map<String, Object> body) {
        int days = 30;
        try {
            if (body.get("days") != null) days = Integer.parseInt(String.valueOf(body.get("days")));
        } catch (NumberFormatException ignored) {
            // keep the default
        }
        admin.setMarketplacePromoted(actor(auth), id, Boolean.TRUE.equals(body.get("promoted")), days,
                body.get("note") == null ? null : String.valueOf(body.get("note")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/country")
    public ResponseEntity<Void> setCountry(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                           @RequestBody Map<String, Object> body) {
        admin.setBusinessCountry(actor(auth), id, String.valueOf(body.get("countryCode")));
        return ResponseEntity.noContent().build();
    }

    // ----- bookings -----

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)
    @GetMapping("/bookings")
    public List<Map<String, Object>> bookings(@RequestParam(required = false) String query,
                                              @RequestParam(required = false) String status,
                                              @RequestParam(required = false) Long businessId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to) {
        return admin.bookings(query, status, businessId, from, to);
    }

    // ----- reviews -----

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.REVIEW)
    @GetMapping("/reviews")
    public List<Map<String, Object>> reviews(@RequestParam(required = false) String query,
                                             @RequestParam(required = false) Integer maxRating) {
        return admin.reviews(query, maxRating);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.REVIEW)
    @DeleteMapping("/reviews/{id}")
    public ResponseEntity<Void> deleteReview(Authentication auth, @PathVariable @IdOf(PublicIdKind.REVIEW) long id) {
        admin.deleteReview(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    // ----- photo moderation -----

    /** Recent uploads, newest first, with where each one is shown. ?purpose=REVIEW etc. */
    @GetMapping("/uploads")
    public List<Map<String, Object>> uploads(@RequestParam(required = false) String purpose,
                                             @org.springframework.web.bind.annotation.RequestParam(defaultValue = "60") int limit) {
        return media.recent(purpose, limit);
    }

    /** Take a photo down everywhere it is used. */
    @DeleteMapping("/uploads/{id}")
    public ResponseEntity<Void> removeUpload(Authentication auth, @PathVariable java.util.UUID id,
                                             @RequestParam(required = false) String reason) {
        media.remove(actor(auth), id, reason);
        return ResponseEntity.noContent().build();
    }

    // ----- administrators and the audit trail -----

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @GetMapping("/admins")
    public List<Map<String, Object>> admins() {
        return admin.admins();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PutMapping("/admins/{userId}")
    public ResponseEntity<Void> setAdmin(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long userId,
                                         @RequestBody Map<String, Object> body) {
        admin.setAdmin(actor(auth), userId, Boolean.TRUE.equals(body.get("admin")));
        return ResponseEntity.noContent().build();
    }

    /** Change a level, or (with `email`) invite someone. */
    @PutMapping("/admins/{userId}/level")
    public ResponseEntity<Void> setAdminLevel(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long userId,
                                              @RequestBody Map<String, Object> body) {
        admin.setAdminLevel(actor(auth), userId, str(body.get("level")));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/admins/invite")
    public Map<String, Object> inviteAdmin(Authentication auth, @RequestBody Map<String, Object> body) {
        return admin.inviteAdmin(actor(auth), str(body.get("email")), str(body.get("level")), str(body.get("firstName")));
    }

    /** Who am I, and what may I do: the admin app hides what the server would refuse. */
    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) {
        return Map.of("email", actor(auth), "level", admin.levelOf(actor(auth)));
    }

    /**
     * What people inside the salon did (owner, administrators, specialists): every write the apps made, with who made it
     * and whether it went through. This is the salon-side log (audit_log); it is admin-only, salons never see it.
     */
    @GetMapping("/businesses/{id}/activity")
    public List<Map<String, Object>> businessActivity(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                                      @RequestParam(defaultValue = "300") int limit) {
        return salonActivity.forBusiness(id, null, null, null, null, limit, 0);
    }

    /** The audit trail of one salon. The trail stores the salon's internal id, the console only knows its public id. */
    @GetMapping("/businesses/{id}/audit")
    public List<Map<String, Object>> businessAudit(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return admin.auditFor("business", String.valueOf(id), 300);
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@RequestParam(required = false) String actor,
                                           @RequestParam(required = false) String action,
                                           @RequestParam(required = false) String q,
                                           @RequestParam(required = false) Integer days,
                                           @RequestParam(defaultValue = "300") int limit) {
        return admin.auditLog(actor, action, q, days, limit);
    }

    /** GDPR right of access for one account: what booqi holds about them, as one JSON download. */
    @GetMapping("/users/{id}/export")
    public Map<String, Object> exportUser(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id) {
        return admin.exportUserData(actor(auth), id);
    }

    // ----- customers -----

    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.USER, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "ownedSalons", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS), @com.booksy.platform.ids.api.IdsOut.Nest(key = "teamSalons", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/customers")
    public List<Map<String, Object>> customers(@RequestParam(required = false) String query) {
        List<Map<String, Object>> rows = admin.customers(query);
        lists.enrichCustomers(rows);
        return rows;
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PutMapping("/customers/{id}/active")
    public ResponseEntity<Void> setCustomerActive(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                                  @RequestBody Map<String, Object> body) {
        admin.setCustomerActive(actor(auth), id, Boolean.TRUE.equals(body.get("active")));
        return ResponseEntity.noContent().build();
    }

    // ----- drill-downs, money, growth, health -----

    /** One salon opened up: owner, team, money, bookings, reviews, subscription. */
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "business", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS), @com.booksy.platform.ids.api.IdsOut.Nest(key = "staff", kind = com.booksy.platform.ids.api.PublicIdKind.STAFF), @com.booksy.platform.ids.api.IdsOut.Nest(key = "services", kind = com.booksy.platform.ids.api.PublicIdKind.SERVICE), @com.booksy.platform.ids.api.IdsOut.Nest(key = "recentSales", kind = com.booksy.platform.ids.api.PublicIdKind.SALE)})
    @GetMapping("/businesses/{id}/detail")
    public Map<String, Object> businessDetail(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return insights.businessDetail(id);
    }

    /** One customer across every salon they have used. */
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.USER, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "user", kind = com.booksy.platform.ids.api.PublicIdKind.USER), @com.booksy.platform.ids.api.IdsOut.Nest(key = "salons", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS), @com.booksy.platform.ids.api.IdsOut.Nest(key = "ownedSalons", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS), @com.booksy.platform.ids.api.IdsOut.Nest(key = "teamSalons", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/customers/{id}/detail")
    public Map<String, Object> customerDetail(@PathVariable @IdOf(PublicIdKind.USER) long id) {
        Map<String, Object> detail = insights.customerDetail(id);
        if (detail.get("user") instanceof Map<?, ?>) {
            @SuppressWarnings("unchecked")
            Map<String, Object> user = (Map<String, Object>) detail.get("user");
            lists.enrichCustomerUser(user);
        }
        return detail;
    }

    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "topBusinesses", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/finance")
    public Map<String, Object> finance(@RequestParam(required = false) String from,
                                       @RequestParam(required = false) String to) {
        return insights.finance(from, to);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) // rows carry business_id (well-known), no own id
    @GetMapping("/subscriptions")
    public List<Map<String, Object>> subscriptions(@RequestParam(required = false) String status) {
        return insights.subscriptions(status);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/subscription")
    public ResponseEntity<Void> setSubscription(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                                @RequestBody Map<String, Object> body) {
        insights.setSubscription(actor(auth), id, str(body.get("planKey")), str(body.get("status")),
                str(body.get("currentPeriodEnd")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/featured")
    public ResponseEntity<Void> setFeatured(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                            @RequestBody Map<String, Object> body) {
        insights.setBusinessFeatured(actor(auth), id, str(body.get("until")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS_CATEGORY)
    @PutMapping("/categories/{id}/active")
    public ResponseEntity<Void> setCategoryActive(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS_CATEGORY) long id,
                                                  @RequestBody Map<String, Object> body) {
        admin.setCategoryActive(actor(auth), id, Boolean.TRUE.equals(body.get("active")));
        return ResponseEntity.noContent().build();
    }

    /** The ids in the order they should appear in the apps. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS_CATEGORY)
    @PutMapping("/categories/order")
    public ResponseEntity<Void> reorderCategories(Authentication auth, @RequestBody Map<String, Object> body) {
        Object ids = body.get("ids");
        admin.reorderCategories(actor(auth), ids instanceof List<?> list ? List.copyOf(list) : List.of());
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "topReferrers", kind = com.booksy.platform.ids.api.PublicIdKind.USER)})
    @GetMapping("/growth")
    public Map<String, Object> growth() {
        return insights.growth();
    }

    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "businesses", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS), @com.booksy.platform.ids.api.IdsOut.Nest(key = "customers", kind = com.booksy.platform.ids.api.PublicIdKind.USER), @com.booksy.platform.ids.api.IdsOut.Nest(key = "staff", kind = com.booksy.platform.ids.api.PublicIdKind.STAFF), @com.booksy.platform.ids.api.IdsOut.Nest(key = "bookings", kind = com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)})
    @GetMapping("/search")
    public Map<String, Object> search(@RequestParam(required = false) String query) {
        return insights.search(query);
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return insights.health();
    }

    // ----- running the marketplace -----

    /** Salons that signed up and never became bookable, and salons that went quiet. */
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "blocked", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS), @com.booksy.platform.ids.api.IdsOut.Nest(key = "goneQuiet", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/activation")
    public Map<String, Object> activation() {
        return ops.activation();
    }

    /** Cohorts, repeat rate, and the salons customers are being let down by. */
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "qualityByBusiness", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
    @GetMapping("/retention")
    public Map<String, Object> retention() {
        return ops.retention();
    }

    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.REVIEW, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "needsLook", kind = com.booksy.platform.ids.api.PublicIdKind.REVIEW), @com.booksy.platform.ids.api.IdsOut.Nest(key = "hidden", kind = com.booksy.platform.ids.api.PublicIdKind.REVIEW)})
    @GetMapping("/moderation")
    public Map<String, Object> moderation() {
        return ops.moderation();
    }

    /** Off the public page, still in the database — reversible, unlike delete. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.REVIEW)
    @PutMapping("/reviews/{id}/hidden")
    public ResponseEntity<Void> setReviewHidden(Authentication auth, @PathVariable @IdOf(PublicIdKind.REVIEW) long id,
                                                @RequestBody Map<String, Object> body) {
        ops.setReviewHidden(actor(auth), id, Boolean.TRUE.equals(body.get("hidden")), str(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/integrations")
    public Map<String, Object> integrations() {
        return ops.integrations();
    }

    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.USER, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "lockedOut", kind = com.booksy.platform.ids.api.PublicIdKind.USER), @com.booksy.platform.ids.api.IdsOut.Nest(key = "busiestSessions", kind = com.booksy.platform.ids.api.PublicIdKind.USER), @com.booksy.platform.ids.api.IdsOut.Nest(key = "admins", kind = com.booksy.platform.ids.api.PublicIdKind.USER)})
    @GetMapping("/security")
    public Map<String, Object> security() {
        return ops.security();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PostMapping("/users/{id}/end-sessions")
    public ResponseEntity<Void> endSessions(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id) {
        ops.endSessions(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    /** What support already knows about this salon, customer or booking. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ADMIN_NOTE)
    @GetMapping("/notes")
    public List<Map<String, Object>> notes(@RequestParam String targetType, @RequestParam String targetId) {
        return ops.notes(targetType, targetId);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ADMIN_NOTE)
    @PostMapping("/notes")
    public ResponseEntity<Void> addNote(Authentication auth, @RequestBody Map<String, Object> body) {
        ops.addNote(actor(auth), str(body.get("targetType")), str(body.get("targetId")),
                str(body.get("body")), Boolean.TRUE.equals(body.get("pinned")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.ADMIN_NOTE)
    @DeleteMapping("/notes/{id}")
    public ResponseEntity<Void> deleteNote(Authentication auth, @PathVariable @IdOf(PublicIdKind.ADMIN_NOTE) long id) {
        ops.deleteNote(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    // ----- putting things right -----

    /** Move a booking to the state it should have been in. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)
    @PutMapping("/bookings/{id}/status")
    public ResponseEntity<Void> setBookingStatus(Authentication auth, @PathVariable("id") String bookingRef,
                                                 @RequestBody Map<String, Object> body) {
        support.setBookingStatus(actor(auth), bookingRefs.resolve(bookingRef), str(body.get("status")), str(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    /** Money handed back outside Stripe, recorded so the books match reality. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.REFUND)
    @PostMapping("/refunds")
    public ResponseEntity<Void> recordRefund(Authentication auth, @RequestBody Map<String, Object> body) {
        support.recordRefund(actor(auth),
                bookingRefs.resolveOrNull(body.get("bookingId") == null ? null : String.valueOf(body.get("bookingId"))),
                com.booksy.platform.ids.api.IdRefs.toId(publicIds, com.booksy.platform.ids.api.PublicIdKind.SALE, body.get("saleId")),
                body.get("amount") == null ? 0 : Double.parseDouble(String.valueOf(body.get("amount"))),
                str(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    /** Correct a salon's own details on its behalf. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}")
    public ResponseEntity<Void> updateBusiness(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                               @RequestBody Map<String, Object> body) {
        support.updateBusiness(actor(auth), id, body);
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS)
    @PutMapping("/businesses/{id}/owner")
    public ResponseEntity<Void> setBusinessOwner(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                                 @RequestBody Map<String, Object> body) {
        support.setBusinessOwner(actor(auth), id, com.booksy.platform.ids.api.IdRefs.toId(publicIds, com.booksy.platform.ids.api.PublicIdKind.USER, body.get("userId")));
        return ResponseEntity.noContent().build();
    }

    /** The temporary password comes back once, in the response, and is never stored. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PostMapping("/users/{id}/password")
    public Map<String, Object> resetPassword(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id) {
        return support.resetPassword(actor(auth), id);
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PutMapping("/users/{id}/unlock")
    public ResponseEntity<Void> unlockUser(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id) {
        support.unlockUser(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PutMapping("/users/{id}/verify-email")
    public ResponseEntity<Void> verifyEmail(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id) {
        support.verifyEmail(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PutMapping("/users/{id}/email")
    public ResponseEntity<Void> changeEmail(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                            @RequestBody Map<String, Object> body) {
        support.changeEmail(actor(auth), id, str(body.get("email")));
        return ResponseEntity.noContent().build();
    }

    /** The erasure request. Irreversible, so the account's own address confirms it. */
    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.USER)
    @PostMapping("/users/{id}/erase")
    public ResponseEntity<Void> eraseUser(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                          @RequestBody Map<String, Object> body) {
        support.anonymiseCustomer(actor(auth), id, str(body.get("confirmEmail")));
        return ResponseEntity.noContent().build();
    }

    @com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.GIFT_CARD)
    @PutMapping("/gift-cards/{code}/void")
    public ResponseEntity<Void> voidGiftCard(Authentication auth, @PathVariable String code,
                                             @RequestBody Map<String, Object> body) {
        support.voidGiftCard(actor(auth), code, str(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    /** Who is doing this, for the audit trail. */
    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }

    private static String str(Object value) {
        if (value == null) return null;
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? null : text;
    }
}

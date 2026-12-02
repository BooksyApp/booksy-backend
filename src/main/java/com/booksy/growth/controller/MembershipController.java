package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.MembershipService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Memberships from both sides: the salon defining plans, and the customer holding them.
 *
 * The business routes sit under /api/businesses/{businessId}/... so the tenant filter
 * checks ownership; the customer routes are keyed by the caller's own token.
 */
@RestController
@RequiredArgsConstructor
public class MembershipController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final MembershipService memberships;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    // ----- salon side -----

    @GrowthIdsOut.Out(PublicIdKind.MEMBERSHIP)
    @GetMapping("/api/businesses/{businessId}/memberships")
    public List<Map<String, Object>> list(@PathVariable long businessId,
                                          @RequestParam(defaultValue = "false") boolean activeOnly) {
        requireFeature("memberships", businessId);
        return memberships.listForBusiness(businessId, activeOnly);
    }

    @GrowthIdsOut.Out(PublicIdKind.MEMBERSHIP)
    @PostMapping("/api/businesses/{businessId}/memberships")
    public ResponseEntity<Map<String, Object>> create(@PathVariable long businessId,
                                                      @RequestBody Map<String, Object> body) {
        requireFeature("memberships", businessId);
        return ResponseEntity.status(HttpStatus.CREATED).body(memberships.create(businessId,
                GrowthIdsOut.in(publicIds, body, Map.of("serviceId", PublicIdKind.SERVICE), businessId)));
    }

    @GrowthIdsOut.Out(PublicIdKind.MEMBERSHIP)
    @PutMapping("/api/businesses/{businessId}/memberships/{id}")
    public Map<String, Object> update(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id,
                                      @RequestBody Map<String, Object> body) {
        requireFeature("memberships", businessId);
        return memberships.update(businessId, id,
                GrowthIdsOut.in(publicIds, body, Map.of("serviceId", PublicIdKind.SERVICE), businessId));
    }

    /** FG-W4-08: freeze a member's plan for some days; the renewal moves by the same days. */
    @PostMapping("/api/businesses/{businessId}/memberships/members/{id}/freeze")
    public Map<String, Object> freeze(@PathVariable long businessId,
            @PathVariable @IdOf(PublicIdKind.CLIENT_MEMBERSHIP) long id, @RequestBody Map<String, Object> body) {
        requireFeature("memberships", businessId);
        if (!(body.get("days") instanceof Number days)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "days is required");
        }
        return memberships.freeze(businessId, id, days.intValue());
    }

    @DeleteMapping("/api/businesses/{businessId}/memberships/{id}")
    public ResponseEntity<Void> deactivate(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id) {
        requireFeature("memberships", businessId);
        memberships.deactivate(businessId, id);
        return ResponseEntity.noContent().build();
    }

    /** The services a plan covers. An empty list means every service at the salon. */
    @GrowthIdsOut.Out(PublicIdKind.SERVICE)
    @GetMapping("/api/businesses/{businessId}/memberships/{id}/services")
    public List<Long> services(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id) {
        requireFeature("memberships", businessId);
        return memberships.servicesOf(id);
    }

    @GrowthIdsOut.Out(PublicIdKind.SERVICE)
    @PutMapping("/api/businesses/{businessId}/memberships/{id}/services")
    public List<Long> setServices(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id,
                                  @RequestBody Map<String, Object> body) {
        requireFeature("memberships", businessId);
        Object ids = GrowthIdsOut.in(publicIds, body, Map.of("serviceIds", PublicIdKind.SERVICE), businessId)
                .get("serviceIds");
        memberships.setServices(businessId, id,
                ids instanceof List<?> list ? new java.util.ArrayList<Object>(list) : List.of());
        return memberships.servicesOf(id);
    }

    @GrowthIdsOut.Out(PublicIdKind.CLIENT_MEMBERSHIP)
    @GetMapping("/api/businesses/{businessId}/memberships/members")
    public List<Map<String, Object>> members(@PathVariable long businessId) {
        requireFeature("memberships", businessId);
        return memberships.membersOf(businessId);
    }

    // ----- customer side -----

    @GrowthIdsOut.Out(PublicIdKind.CLIENT_MEMBERSHIP)
    @GetMapping("/api/customer/memberships")
    public List<Map<String, Object>> mine(Authentication auth) {
        if (com.booksy.platform.features.FeatureGate.off(features, "memberships", null)) return List.of();
        return memberships.forCustomer(requireEmail(auth));
    }

    /** What a salon offers, for the customer looking at its profile. */
    @GrowthIdsOut.Out(PublicIdKind.MEMBERSHIP)
    @GetMapping("/api/customer/memberships/offered")
    public List<Map<String, Object>> offered(Authentication auth, @RequestParam long businessId) {
        if (com.booksy.platform.features.FeatureGate.off(features, "memberships", businessId)) return List.of();
        requireEmail(auth);
        return memberships.listForBusiness(businessId, true);
    }

    @GrowthIdsOut.Out(PublicIdKind.CLIENT_MEMBERSHIP)
    @PostMapping("/api/customer/memberships/join")
    public Map<String, Object> join(Authentication auth, @RequestBody Map<String, Object> body) {
        requireFeature("memberships", null);
        Object id = body.get("membershipId");
        if (id == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "membershipId is required");
        // Any salon's plan: resolved unscoped; join() checks the plan is active and offered.
        return memberships.join(requireEmail(auth), GrowthIdsOut.in(publicIds, PublicIdKind.MEMBERSHIP, id, null));
    }

    @GrowthIdsOut.Out(PublicIdKind.CLIENT_MEMBERSHIP)
    @PostMapping("/api/customer/memberships/{id}/cancel")
    public Map<String, Object> cancel(Authentication auth, @PathVariable @IdOf(PublicIdKind.CLIENT_MEMBERSHIP) long id) {
        return memberships.cancel(requireEmail(auth), id);
    }

    private static String requireEmail(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }
}

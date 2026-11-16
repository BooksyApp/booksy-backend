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

    private final MembershipService memberships;

    // ----- salon side -----

    @GetMapping("/api/businesses/{businessId}/memberships")
    public List<Map<String, Object>> list(@PathVariable long businessId,
                                          @RequestParam(defaultValue = "false") boolean activeOnly) {
        return memberships.listForBusiness(businessId, activeOnly);
    }

    @PostMapping("/api/businesses/{businessId}/memberships")
    public ResponseEntity<Map<String, Object>> create(@PathVariable long businessId,
                                                      @RequestBody Map<String, Object> body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(memberships.create(businessId, body));
    }

    @PutMapping("/api/businesses/{businessId}/memberships/{id}")
    public Map<String, Object> update(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id,
                                      @RequestBody Map<String, Object> body) {
        return memberships.update(businessId, id, body);
    }

    @DeleteMapping("/api/businesses/{businessId}/memberships/{id}")
    public ResponseEntity<Void> deactivate(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id) {
        memberships.deactivate(businessId, id);
        return ResponseEntity.noContent().build();
    }

    /** The services a plan covers. An empty list means every service at the salon. */
    @GetMapping("/api/businesses/{businessId}/memberships/{id}/services")
    public List<Long> services(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id) {
        return memberships.servicesOf(id);
    }

    @PutMapping("/api/businesses/{businessId}/memberships/{id}/services")
    public List<Long> setServices(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MEMBERSHIP) long id,
                                  @RequestBody Map<String, Object> body) {
        Object ids = body.get("serviceIds");
        memberships.setServices(businessId, id,
                ids instanceof List<?> list ? new java.util.ArrayList<Object>(list) : List.of());
        return memberships.servicesOf(id);
    }

    @GetMapping("/api/businesses/{businessId}/memberships/members")
    public List<Map<String, Object>> members(@PathVariable long businessId) {
        return memberships.membersOf(businessId);
    }

    // ----- customer side -----

    @GetMapping("/api/customer/memberships")
    public List<Map<String, Object>> mine(Authentication auth) {
        return memberships.forCustomer(requireEmail(auth));
    }

    /** What a salon offers, for the customer looking at its profile. */
    @GetMapping("/api/customer/memberships/offered")
    public List<Map<String, Object>> offered(Authentication auth, @RequestParam long businessId) {
        requireEmail(auth);
        return memberships.listForBusiness(businessId, true);
    }

    @PostMapping("/api/customer/memberships/join")
    public Map<String, Object> join(Authentication auth, @RequestBody Map<String, Object> body) {
        Object id = body.get("membershipId");
        if (id == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "membershipId is required");
        return memberships.join(requireEmail(auth), Long.parseLong(String.valueOf(id)));
    }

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

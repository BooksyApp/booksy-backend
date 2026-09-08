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

    private final PlatformAdminService admin;
    private final PlatformInsightsService insights;

    @GetMapping("/overview")
    public Map<String, Object> overview() {
        return admin.overview();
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

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        return admin.settings();
    }

    @PutMapping("/settings")
    public ResponseEntity<Void> saveSettings(Authentication auth, @RequestBody Map<String, Object> body) {
        admin.saveSettings(actor(auth), body);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/categories")
    public List<Map<String, Object>> categories() {
        return admin.categories();
    }

    @PostMapping("/categories")
    public ResponseEntity<Void> saveCategory(Authentication auth, @RequestBody Map<String, Object> body) {
        admin.saveCategory(actor(auth), body);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/categories/{id}")
    public ResponseEntity<Void> deleteCategory(Authentication auth, @PathVariable long id) {
        admin.deleteCategory(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    // ----- businesses -----

    @GetMapping("/businesses")
    public List<Map<String, Object>> businesses(@RequestParam(required = false) String query,
                                                @RequestParam(required = false) String country,
                                                @RequestParam(required = false) String status) {
        return admin.businesses(query, country, status);
    }

    @GetMapping("/businesses/{id}")
    public Map<String, Object> business(@PathVariable long id) {
        return admin.business(id);
    }

    @PutMapping("/businesses/{id}/suspended")
    public ResponseEntity<Void> setSuspended(Authentication auth, @PathVariable long id,
                                             @RequestBody Map<String, Object> body) {
        admin.setBusinessSuspended(actor(auth), id, Boolean.TRUE.equals(body.get("suspended")),
                body.get("reason") == null ? null : String.valueOf(body.get("reason")));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/businesses/{id}/country")
    public ResponseEntity<Void> setCountry(Authentication auth, @PathVariable long id,
                                           @RequestBody Map<String, Object> body) {
        admin.setBusinessCountry(actor(auth), id, String.valueOf(body.get("countryCode")));
        return ResponseEntity.noContent().build();
    }

    // ----- bookings -----

    @GetMapping("/bookings")
    public List<Map<String, Object>> bookings(@RequestParam(required = false) String query,
                                              @RequestParam(required = false) String status,
                                              @RequestParam(required = false) Long businessId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to) {
        return admin.bookings(query, status, businessId, from, to);
    }

    // ----- reviews -----

    @GetMapping("/reviews")
    public List<Map<String, Object>> reviews(@RequestParam(required = false) String query,
                                             @RequestParam(required = false) Integer maxRating) {
        return admin.reviews(query, maxRating);
    }

    @DeleteMapping("/reviews/{id}")
    public ResponseEntity<Void> deleteReview(Authentication auth, @PathVariable long id) {
        admin.deleteReview(actor(auth), id);
        return ResponseEntity.noContent().build();
    }

    // ----- administrators and the audit trail -----

    @GetMapping("/admins")
    public List<Map<String, Object>> admins() {
        return admin.admins();
    }

    @PutMapping("/admins/{userId}")
    public ResponseEntity<Void> setAdmin(Authentication auth, @PathVariable long userId,
                                         @RequestBody Map<String, Object> body) {
        admin.setAdmin(actor(auth), userId, Boolean.TRUE.equals(body.get("admin")));
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit() {
        return admin.auditLog();
    }

    // ----- customers -----

    @GetMapping("/customers")
    public List<Map<String, Object>> customers(@RequestParam(required = false) String query) {
        return admin.customers(query);
    }

    @PutMapping("/customers/{id}/active")
    public ResponseEntity<Void> setCustomerActive(Authentication auth, @PathVariable long id,
                                                  @RequestBody Map<String, Object> body) {
        admin.setCustomerActive(actor(auth), id, Boolean.TRUE.equals(body.get("active")));
        return ResponseEntity.noContent().build();
    }

    // ----- drill-downs, money, growth, health -----

    /** One salon opened up: owner, team, money, bookings, reviews, subscription. */
    @GetMapping("/businesses/{id}/detail")
    public Map<String, Object> businessDetail(@PathVariable long id) {
        return insights.businessDetail(id);
    }

    /** One customer across every salon they have used. */
    @GetMapping("/customers/{id}/detail")
    public Map<String, Object> customerDetail(@PathVariable long id) {
        return insights.customerDetail(id);
    }

    @GetMapping("/finance")
    public Map<String, Object> finance(@RequestParam(required = false) String from,
                                       @RequestParam(required = false) String to) {
        return insights.finance(from, to);
    }

    @GetMapping("/subscriptions")
    public List<Map<String, Object>> subscriptions(@RequestParam(required = false) String status) {
        return insights.subscriptions(status);
    }

    @PutMapping("/businesses/{id}/subscription")
    public ResponseEntity<Void> setSubscription(Authentication auth, @PathVariable long id,
                                                @RequestBody Map<String, Object> body) {
        insights.setSubscription(actor(auth), id, str(body.get("planKey")), str(body.get("status")),
                str(body.get("currentPeriodEnd")));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/businesses/{id}/featured")
    public ResponseEntity<Void> setFeatured(Authentication auth, @PathVariable long id,
                                            @RequestBody Map<String, Object> body) {
        insights.setBusinessFeatured(actor(auth), id, str(body.get("until")));
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/categories/{id}/active")
    public ResponseEntity<Void> setCategoryActive(Authentication auth, @PathVariable long id,
                                                  @RequestBody Map<String, Object> body) {
        admin.setCategoryActive(actor(auth), id, Boolean.TRUE.equals(body.get("active")));
        return ResponseEntity.noContent().build();
    }

    /** The ids in the order they should appear in the apps. */
    @PutMapping("/categories/order")
    public ResponseEntity<Void> reorderCategories(Authentication auth, @RequestBody Map<String, Object> body) {
        Object ids = body.get("ids");
        admin.reorderCategories(actor(auth), ids instanceof List<?> list ? List.copyOf(list) : List.of());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/growth")
    public Map<String, Object> growth() {
        return insights.growth();
    }

    @GetMapping("/search")
    public Map<String, Object> search(@RequestParam(required = false) String query) {
        return insights.search(query);
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return insights.health();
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

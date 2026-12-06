package com.booksy.platform.analytics.v2;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Analytics v2, SALONS &amp; STAFF page. FULL admins only. */
@RestController
@RequestMapping("/api/admin/analytics/v2/salons")
@PreAuthorize("hasRole('ADMIN')")
public class SalonsV2Controller {

    private final SalonsService salons;

    public SalonsV2Controller(SalonsService salons) {
        this.salons = salons;
    }

    @GetMapping("/active")
    public Map<String, Object> active(V2Query q) {
        return salons.active(q.window());
    }

    @GetMapping("/quiet")
    public Map<String, Object> quiet(V2Query q, @RequestParam(defaultValue = "14") int days) {
        return salons.quiet(q.window(), days);
    }

    @GetMapping("/approval-time")
    public Map<String, Object> approvalTime(V2Query q) {
        return salons.approvalTime(q.window());
    }

    @GetMapping("/coverage")
    public Map<String, Object> coverage(V2Query q) {
        return salons.coverage(q.window());
    }

    @GetMapping("/services")
    public Map<String, Object> services(V2Query q) {
        return salons.services(q.window());
    }

    @GetMapping("/staff")
    public Map<String, Object> staff(V2Query q) {
        return salons.staff(q.window());
    }

    @GetMapping("/coverage-matrix")
    public Map<String, Object> coverageMatrix(V2Query q) {
        return salons.coverageMatrix(q.window());
    }

    @GetMapping("/utilisation")
    public Map<String, Object> utilisation(V2Query q, @RequestParam(defaultValue = "salon") String level, @RequestParam(defaultValue = "20") int limit,
            @RequestParam(defaultValue = "desc") String order) {
        try {
            return salons.utilisation(q.window(), level, limit, order);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}

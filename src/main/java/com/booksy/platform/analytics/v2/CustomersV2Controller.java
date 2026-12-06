package com.booksy.platform.analytics.v2;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Analytics v2, CUSTOMERS page. FULL admins only. */
@RestController
@RequestMapping("/api/admin/analytics/v2/customers")
@PreAuthorize("hasRole('ADMIN')")
public class CustomersV2Controller {

    private final CustomersService customers;

    public CustomersV2Controller(CustomersService customers) {
        this.customers = customers;
    }

    @GetMapping("/active")
    public Map<String, Object> active(V2Query q) {
        return customers.active(q.window());
    }

    @GetMapping("/activation")
    public Map<String, Object> activation(V2Query q) {
        return customers.activation(q.window(90));
    }

    @GetMapping("/cohorts")
    public Map<String, Object> cohorts(V2Query q, @RequestParam(required = false) String basis) {
        try {
            return customers.cohorts(q.window(90), basis);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/gaps")
    public Map<String, Object> gaps(V2Query q) {
        return customers.gaps(q.window(90));
    }

    @GetMapping("/segments")
    public Map<String, Object> segments(V2Query q) {
        return customers.segments(q.window());
    }

    @GetMapping("/registration-wall")
    public Map<String, Object> registrationWall(V2Query q) {
        return customers.registrationWall(q.window());
    }

    @GetMapping("/ltv")
    public Map<String, Object> ltv(V2Query q) {
        return customers.ltv(q.window(180));
    }

    @GetMapping("/demand-by-district")
    public Map<String, Object> demandByDistrict(V2Query q) {
        return customers.demandByDistrict(q.window());
    }
}

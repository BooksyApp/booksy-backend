package com.booksy.booking.controller;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.PeakPricing;
import com.booksy.booking.service.PeakPricing.Rule;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W4-06: a service's peak-hour surcharge rules. Edited from the service form in the hub, with the
 * same access as the salon's other booking settings (the SlotDiscountController pattern).
 */
@RestController
public class ServicePeakPricingController {

    private final JdbcTemplate jdbc;

    public ServicePeakPricingController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/bookings/business/{businessId}/services/{serviceId}/peak-pricing")
    public List<Rule> get(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId) {
        return PeakPricing.rules(jdbc, businessId, serviceId);
    }

    @PutMapping("/api/bookings/business/{businessId}/services/{serviceId}/peak-pricing")
    @Transactional
    public List<Rule> replace(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId,
                              @RequestBody List<Rule> rules) {
        PeakPricing.replace(jdbc, businessId, serviceId, rules);
        return PeakPricing.rules(jdbc, businessId, serviceId);
    }
}

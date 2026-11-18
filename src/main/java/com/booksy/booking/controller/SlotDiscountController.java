package com.booksy.booking.controller;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.SlotDiscounts;
import com.booksy.booking.service.SlotDiscounts.Rule;

/**
 * FG-W2-09: the salon's quiet-hour and last-minute offers. Who may edit: BOOKINGS_ALL
 * (TeamPermissions); reading is open to the team.
 */
@RestController
public class SlotDiscountController {

    private final JdbcTemplate jdbc;

    public SlotDiscountController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/bookings/business/{businessId}/slot-discounts")
    public List<Rule> get(@PathVariable long businessId) {
        return SlotDiscounts.rules(jdbc, businessId);
    }

    @PutMapping("/api/bookings/business/{businessId}/slot-discounts")
    @Transactional
    public List<Rule> replace(@PathVariable long businessId, @RequestBody List<Rule> rules) {
        SlotDiscounts.replace(jdbc, businessId, rules);
        return SlotDiscounts.rules(jdbc, businessId);
    }
}

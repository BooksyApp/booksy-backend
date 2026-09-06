package com.booksy.booking.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.model.WaitlistEntry;
import com.booksy.booking.service.WaitlistService;

/**
 * salon-hub #45: the waitlist was reachable only through {@code /api/customer/waitlist},
 * where every read is scoped to the authenticated customer. A salon had no way to see who
 * was waiting on it, so the feature was invisible to the only people who could act on it —
 * and the notify-on-cancellation path fired at clients nobody in the business knew existed.
 *
 * Separate controller rather than another mapping on WaitlistController: that one is
 * customer-authenticated end to end, and mixing a business-scoped read into it would put
 * two different authorisation models in one class.
 */
@RestController
@RequestMapping("/api/waitlist")
public class BusinessWaitlistController {

    private final WaitlistService service;

    public BusinessWaitlistController(WaitlistService service) {
        this.service = service;
    }

    /** Everyone waiting on this business, newest first. Tenant-scoped by the /api filter. */
    @GetMapping("/business/{businessId}")
    public List<WaitlistEntry> listForBusiness(@PathVariable Long businessId) {
        return service.listForBusiness(businessId);
    }
}

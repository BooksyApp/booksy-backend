package com.booksy.growth.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.SalonReferralService;

/** A salon's own referral code, who it invited, and the free months that earned. */
@RestController
@RequestMapping("/api/businesses/{businessId}/salon-referral")
@RequiredArgsConstructor
public class SalonReferralController {

    private final SalonReferralService referrals;

    @GetMapping
    public Map<String, Object> summary(@PathVariable long businessId) {
        return referrals.summaryFor(businessId);
    }
}

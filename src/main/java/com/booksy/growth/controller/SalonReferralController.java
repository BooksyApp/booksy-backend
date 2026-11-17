package com.booksy.growth.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.SalonReferralService;
import com.booksy.platform.ids.api.PublicIdKind;

/** Salon → salon invites ("Salon dəvət et"). Tenant-scoped by the salon in the path. */
@RestController
@RequestMapping("/api/referrals/salon/business/{businessId}")
public class SalonReferralController {

    private final SalonReferralService salons;

    public SalonReferralController(SalonReferralService salons) {
        this.salons = salons;
    }

    /** This salon's invite code (created on first ask) and what it has earned. */
    @GrowthIdsOut.Out(PublicIdKind.REFERRAL_CODE)
    @GetMapping
    public Map<String, Object> card(@PathVariable long businessId) {
        return salons.card(businessId);
    }

    /** This (new) salon was invited with {@code code}. */
    @PostMapping("/claim")
    public Map<String, Object> claim(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        Object code = body == null ? null : body.get("code");
        return salons.claim(businessId, code == null ? null : String.valueOf(code));
    }
}

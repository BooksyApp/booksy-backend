package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.ReferralService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * salon-hub #32: the Referral Program page was dead on arrival — referralService.ts
 * called nine endpoints and there was no ReferralController at all. These are those nine,
 * with the paths the client already uses, so no frontend change is needed to bring the
 * page to life.
 */
@RestController
@RequestMapping("/api/referrals")
public class ReferralController {

    private final ReferralService referrals;

    public ReferralController(ReferralService referrals) {
        this.referrals = referrals;
    }

    @GetMapping("/codes/business/{businessId}")
    public List<Map<String, Object>> codesForBusiness(@PathVariable long businessId) {
        return referrals.listCodes(businessId);
    }

    /** Kept before /codes/{code} would otherwise swallow it — Spring prefers the literal. */
    @GetMapping("/codes/business/{businessId}/universal")
    public Map<String, Object> universalCode(@PathVariable long businessId) {
        return referrals.findUniversal(businessId);
    }

    @GetMapping("/codes/owner/{ownerId}")
    public Map<String, Object> codeForOwner(@PathVariable @IdOf(PublicIdKind.USER) long ownerId) {
        return referrals.findByOwner(ownerId);
    }

    @GetMapping("/codes/{code}")
    public Map<String, Object> byCode(@PathVariable String code) {
        return referrals.findByCode(code);
    }

    @PostMapping("/codes")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createCode(@RequestBody Map<String, Object> body) {
        return referrals.createCode(body);
    }

    @GetMapping("/analytics/business/{businessId}")
    public Map<String, Object> analytics(@PathVariable long businessId) {
        return referrals.analytics(businessId);
    }

    @GetMapping("/usages/business/{businessId}")
    public List<Map<String, Object>> usages(@PathVariable long businessId) {
        return referrals.listUsages(businessId);
    }

    @PostMapping("/use")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> use(@RequestBody Map<String, Object> body) {
        return referrals.use(body);
    }

    /**
     * Settle a pending usage: check the referred client actually became a paying customer,
     * and pay the referrer if so. Safe to call repeatedly — a settled usage is rejected.
     */
    @PutMapping("/usages/{usageId}/process")
    public Map<String, Object> process(@PathVariable @IdOf(PublicIdKind.REFERRAL_USAGE) long usageId) {
        return referrals.process(usageId);
    }
}

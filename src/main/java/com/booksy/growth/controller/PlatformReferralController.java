package com.booksy.growth.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.PlatformReferralService;

/**
 * The referral programme for everyone with an account — customers in the app, owners and
 * staff in salon-hub. Not under /api/customer for that reason.
 */
@RestController
@RequestMapping("/api/referral")
@RequiredArgsConstructor
public class PlatformReferralController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final PlatformReferralService referrals;

    @GetMapping("/me")
    public Map<String, Object> me(Authentication auth) {
        requireFeature("platform_referral", null);
        return referrals.summaryFor(requireEmail(auth));
    }

    @PostMapping("/redeem")
    public Map<String, Object> redeem(Authentication auth, @RequestBody Map<String, Object> body) {
        requireFeature("platform_referral", null);
        Object code = body.get("code");
        return referrals.redeem(requireEmail(auth), code == null ? null : String.valueOf(code));
    }

    private static String requireEmail(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }
}

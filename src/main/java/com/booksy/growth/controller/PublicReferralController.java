package com.booksy.growth.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.PlatformReferralService;

/**
 * Behind the share link https://getbooqi.tech/r/&lt;code&gt;: the landing page asks whether the
 * code is real and who it came from, before anyone has an account. Only a first name leaves.
 */
@RestController
@RequestMapping("/api/public/referral")
@RequiredArgsConstructor
public class PublicReferralController {

    private final PlatformReferralService referrals;

    @GetMapping("/{code}")
    public Map<String, Object> lookup(@PathVariable String code) {
        String name = code.length() > 40 ? null : referrals.referrerFirstName(code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("valid", name != null);
        if (name != null) {
            out.put("code", code.trim().toUpperCase());
            out.put("referrerName", name);
        }
        return out;
    }
}

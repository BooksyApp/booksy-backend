package com.booksy.business.controller;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.business.dto.OnboardingDto;
import com.booksy.business.dto.OnboardingUpdateRequest;
import com.booksy.business.service.OnboardingService;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #288: the business setup wizard state. Tenant-scoped — {@code /api/onboarding:@self}
 * in {@code tenant.mappings} makes TenantAuthorizationFilter require that the caller
 * owns {@code businessId}.
 */
@RestController
@RequestMapping("/api/onboarding")
@RequiredArgsConstructor
@IdsOut(PublicIdKind.BUSINESS)
public class OnboardingController {

    private final OnboardingService onboarding;

    @GetMapping("/{businessId}")
    public OnboardingDto get(@PathVariable long businessId) {
        return onboarding.get(businessId);
    }

    @PutMapping("/{businessId}")
    public OnboardingDto update(@PathVariable long businessId, @Valid @RequestBody OnboardingUpdateRequest body) {
        return onboarding.update(businessId, body);
    }
}

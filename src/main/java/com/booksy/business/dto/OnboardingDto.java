package com.booksy.business.dto;

import java.util.List;

/** #288: where a business is in the setup wizard. */
public record OnboardingDto(
        long businessId,
        String step,
        boolean completed,
        List<String> steps) {

    public static final List<String> STEPS = List.of("PROFILE", "HOURS", "STAFF", "SERVICES", "DONE");
}

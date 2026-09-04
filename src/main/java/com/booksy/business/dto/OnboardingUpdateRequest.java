package com.booksy.business.dto;

import jakarta.validation.constraints.Pattern;

/** #288: advance the wizard. {@code step} = the step just finished; {@code completed} finishes it entirely. */
public record OnboardingUpdateRequest(
        @Pattern(regexp = "PROFILE|HOURS|STAFF|SERVICES|DONE", message = "unknown onboarding step")
        String step,
        Boolean completed) {}

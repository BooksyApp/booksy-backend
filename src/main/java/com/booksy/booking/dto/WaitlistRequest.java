package com.booksy.booking.dto;

import java.time.LocalDate;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record WaitlistRequest(
        @NotNull Long businessId,
        Long staffId,
        @NotNull Long serviceId,
        @Size(max = 255) String clientName,
        String clientPhone,
        @NotNull LocalDate preferredDate,
        String locale   // #306: optional; null/unsupported normalizes to "en"
) {}

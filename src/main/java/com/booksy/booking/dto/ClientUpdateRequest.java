package com.booksy.booking.dto;

import java.time.LocalDate;

import jakarta.validation.constraints.Size;

/**
 * #298: typed body for {@code PUT /api/clients/{id}}. Every field is optional — a
 * null leaves that column unchanged.
 */
public record ClientUpdateRequest(
        @Size(max = 100) String firstName,
        @Size(max = 100) String lastName,
        @Size(max = 255) String email,
        @Size(max = 50) String phone,
        @Size(max = 4000) String notes,
        LocalDate patchTestDate,
        Boolean vip
) {
}

package com.booksy.business.dto;

import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code PUT /api/businesses/{id}}. Every field is optional —
 * a null value leaves that column unchanged (the update is {@code COALESCE}-based).
 */
public record BusinessUpdateRequest(
        @Size(max = 255) String name,
        @Size(max = 100) String category,
        @Size(max = 500) String address,
        @Size(max = 50) String phone,
        @Size(max = 255) String website,
        @Size(max = 2000) String description
) {}

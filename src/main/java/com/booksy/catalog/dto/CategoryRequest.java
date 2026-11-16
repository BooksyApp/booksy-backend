package com.booksy.catalog.dto;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #183: typed, validated body for category create/update — replaces the raw
 * {@code Map<String,Object>} with manual casting. {@code businessId} is only read
 * on the path-less {@code POST /api/categories}; the {@code .../business/{businessId}}
 * variants take it from the path and ignore any body value. {@code name} is
 * optional here (an update may touch only the description) — the create endpoints
 * reject a missing name with a 400.
 */
public record CategoryRequest(
        @Positive(message = "businessId must be positive") @IdOf(PublicIdKind.BUSINESS) Long businessId,
        @Size(max = 255) String name,
        @Size(max = 2000) String description
) {}

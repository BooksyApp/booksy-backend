package com.booksy.business.dto;

import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code POST /api/businesses/{businessId}/branches}. {@code name}
 * defaults to "Branch"; the branch inherits {@code owner_id} from its parent. {@code city}
 * and {@code country} are accepted for body-shape compatibility but, as before, only
 * {@code address} is stored for a branch.
 */
public record BranchCreateRequest(
        @Size(max = 255) String name,
        @Size(max = 500) String address,
        @Size(max = 100) String city,
        @Size(max = 100) String country,
        @Size(max = 50) String phone,
        Double latitude,
        Double longitude
) {}

package com.booksy.catalog.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public record ResourceTypeRequest(
        Long businessId, @NotBlank(message = "name is required") String name,
        @Positive(message = "quantity must be positive") Integer quantity) {}

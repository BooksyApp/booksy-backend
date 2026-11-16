package com.booksy.catalog.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

public record ResourceTypeRequest(
        @IdOf(PublicIdKind.BUSINESS) Long businessId, @NotBlank(message = "name is required") String name,
        @Positive(message = "quantity must be positive") Integer quantity) {}

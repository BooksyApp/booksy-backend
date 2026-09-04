package com.booksy.growth.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** #301: a client buys a package. */
public record BuyPackageRequest(@NotNull @Positive Long clientId, @NotNull @Positive Long packageId) {}

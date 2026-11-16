package com.booksy.growth.dto;

import jakarta.validation.constraints.NotBlank;

/** #301: a client buys a package. */
/** Ids are the legacy number or the public UUID (UUID migration), resolved by the controller. */
public record BuyPackageRequest(@NotBlank String clientId, @NotBlank String packageId) {}

package com.booksy.growth.dto;

import jakarta.validation.constraints.NotNull;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;


/** #301: a client buys a package. */
/** Ids: the legacy number or the public UUID (UUID migration, IdOfJsonModule). */
public record BuyPackageRequest(@NotNull @IdOf(PublicIdKind.CLIENT) Long clientId,
        @NotNull @IdOf(PublicIdKind.SERVICE_PACKAGE) Long packageId) {}

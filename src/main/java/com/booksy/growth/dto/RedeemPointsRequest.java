package com.booksy.growth.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** #300: redeem loyalty points for a discount. */
public record RedeemPointsRequest(@NotNull @Positive Long points) {}

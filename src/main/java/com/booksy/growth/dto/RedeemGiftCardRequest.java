package com.booksy.growth.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** #301: spend an amount off a gift card. */
public record RedeemGiftCardRequest(@NotNull @Positive BigDecimal amount) {}

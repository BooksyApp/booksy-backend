package com.booksy.growth.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/** #301: issue a gift card. */
public record IssueGiftCardRequest(
        @NotNull Object businessId,   // number or public UUID
        @NotNull @Positive BigDecimal amount,
        @Email String email,
        LocalDateTime expiresAt
) {}

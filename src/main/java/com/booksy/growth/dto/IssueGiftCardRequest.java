package com.booksy.growth.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** #301: issue a gift card. */
public record IssueGiftCardRequest(
        @NotNull @IdOf(PublicIdKind.BUSINESS) Long businessId,
        @NotNull @Positive BigDecimal amount,
        @Email String email,
        LocalDateTime expiresAt
) {}

package com.booksy.business.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** #299: a client's review of a completed visit. */
public record CreateReviewRequest(
        @NotNull @Positive @IdOf(PublicIdKind.BUSINESS) Long businessId,
        @NotNull String appointmentId,
        @Positive @IdOf(PublicIdKind.STAFF) Long staffId,
        @NotNull @Min(1) @Max(5) Integer rating,
        @Size(max = 4000) String comment,
        /** Up to three upload ids or URLs from POST /api/uploads (purpose REVIEW). */
        @Size(max = 3) java.util.List<String> photos
) {}

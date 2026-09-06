package com.booksy.business.dto;

import java.util.List;

/** A studio's full public profile (GET /api/public/studios/{id}). */
public record PublicStudioDetailDto(
        long id,
        String name,
        String businessAddress,
        Double latitude,
        Double longitude,
        String about,
        String phone,
        String website,
        String category,
        /**
         * customer-app #4: the deposit this salon requires, as a percent. The columns have
         * existed since V41 and BusinessPolicyApi resolves the rate, but no public endpoint
         * exposed it — so a customer booking at a salon that requires 30% up front was never
         * told, and their booking sat unconfirmed with no explanation.
         */
        java.math.BigDecimal depositPercent,
        Integer cancellationWindowHours,
        java.math.BigDecimal lateCancellationFee,
        /** customer-app #4: the salon's own photo; null falls back to the stock image. */
        String coverImageUrl,
        List<PublicServiceDto> services,
        List<PublicStaffDto> staff,
        List<ReviewDto> reviews
) {}

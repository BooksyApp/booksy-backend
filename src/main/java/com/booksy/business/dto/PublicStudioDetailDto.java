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
        List<PublicServiceDto> services,
        List<PublicStaffDto> staff,
        List<ReviewDto> reviews
) {}

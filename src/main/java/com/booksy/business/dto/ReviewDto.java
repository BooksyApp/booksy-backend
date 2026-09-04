package com.booksy.business.dto;

import java.time.LocalDateTime;

public record ReviewDto(
        Long id,
        Long businessId,
        Long userId,
        Long staffId,
        Long appointmentId,
        Integer rating,
        String comment,
        LocalDateTime createdAt
) {}

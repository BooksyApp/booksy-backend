package com.booksy.business.dto;

/** A bookable service in a studio's public profile. */
public record PublicServiceDto(
        long id,
        String name,
        int durationMinutes,
        double price,
        String description,
        String serviceType,
        String category
) {}

package com.booksy.catalog.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record ServiceDto(
    Long id,
    Long businessId,
    Long categoryId,
    String categoryName,
    String name,
    String description,
    Integer durationMinutes,
    BigDecimal price,
    String serviceType,
    Boolean isActive,
    Boolean isVisible,
    String color,
    String imageUrl,
    String priceType,
    List<Long> staffIds,
    Boolean mobileService,
    Boolean virtualAppointment,
    Integer bookingInterval,
    Integer paddingBefore,
    Integer paddingAfter,
    Integer processingDuring,
    Integer processingAfter,
    LocalDate availableFrom,
    LocalDate availableTo,
    Long resourceTypeId,   // #282
    Boolean isClass,
    Integer maxParticipants
) {}

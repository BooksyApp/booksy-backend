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
    Integer maxParticipants,
    // #114: the salon's offer, on the endpoint the booking flow actually reads.
    //
    // The public studio payload has priced services with the offer applied since V99, but
    // /api/public/{salons,studios}/{id}/services — the first thing the customer app asks,
    // and the list the whole booking flow is built from — returned the list price with no
    // hint an offer existed. A salon that put 50% off an 80 service saw it on its profile
    // and then watched the app charge 80 from the first screen to the last.
    //
    // `price` above is the payable one on these endpoints. These four say what it was and
    // why, and are null on the management endpoints, where the salon is editing the list
    // price and a discounted number would be the wrong thing to put in the box.
    BigDecimal originalPrice,
    BigDecimal discountPercent,
    String discountLabel,
    LocalDate discountEndsOn,
    List<ServiceQuestion> questions,
    String messageToClient,
    Integer parallelClients,
    BigDecimal taxRate,
    // FG-W2-02: per-staff price/duration (only staff who set at least one); empty = none.
    List<StaffServiceOverrideDto> staffOverrides,
    // FG-W3-02: mobile services only; null otherwise.
    BigDecimal travelFee,
    String serviceArea,
    // FG-W6-01: null = business default, 0 = no online payment, 1-99 = deposit %, 100 = full prepay.
    BigDecimal depositPercent,
    // M-02: upper end of a RANGE price; null for every other price type.
    BigDecimal priceMax
) {}

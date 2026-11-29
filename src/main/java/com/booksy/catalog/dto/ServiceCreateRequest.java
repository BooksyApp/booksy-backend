package com.booksy.catalog.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** #147: request-shape validation for service create/update. */
public record ServiceCreateRequest(
    @Positive(message = "businessId must be positive") @IdOf(PublicIdKind.BUSINESS) Long businessId,
    @Positive(message = "categoryId must be positive") @IdOf(PublicIdKind.CATEGORY) Long categoryId,
    @Size(max = 255, message = "name must be at most 255 characters") String name,
    String description,
    @Positive(message = "durationMinutes must be positive") Integer durationMinutes,
    @PositiveOrZero(message = "price cannot be negative") BigDecimal price,
    String serviceType,
    // #179: a hex colour, and an optional http(s) image URL.
    @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "color must be a #RRGGBB hex value") String color,
    @Size(max = 2048) @Pattern(regexp = "^https?://\\S+$", message = "imageUrl must be an http(s) URL") String imageUrl,
    String priceType,
    @IdOf(PublicIdKind.STAFF) List<Long> staffIds,
    Boolean isVisible,
    Boolean mobileService,
    Boolean virtualAppointment,
    @PositiveOrZero Integer bookingInterval,
    @PositiveOrZero Integer paddingBefore,
    @PositiveOrZero Integer paddingAfter,
    @PositiveOrZero Integer processingDuring,
    @PositiveOrZero Integer processingAfter,
    LocalDate availableFrom,   // #277: nullable = always available
    LocalDate availableTo,
    @IdOf(PublicIdKind.RESOURCE_TYPE) Long resourceTypeId,   // #282: optional — a shared physical resource this service requires
    Boolean isClass,   // #280: multiple clients may book the same staff+date+time slot
    @Positive(message = "maxParticipants must be positive") Integer maxParticipants,
    @jakarta.validation.Valid @Size(max = 10) List<ServiceQuestion> questions,   // asked at booking
    @Size(max = 1000) String messageToClient,
    @PositiveOrZero Integer parallelClients,   // 1 = one at a time, 0 = no limit
    @jakarta.validation.constraints.DecimalMin("0") @jakarta.validation.constraints.DecimalMax("100") BigDecimal taxRate,   // null = the business's own rate
    @jakarta.validation.Valid @Size(max = 200) List<StaffServiceOverrideDto> staffOverrides,   // FG-W2-02: null = leave untouched
    @PositiveOrZero(message = "travelFee cannot be negative") BigDecimal travelFee,   // FG-W3-02: mobile services only
    @Size(max = 500) String serviceArea,   // FG-W3-02: free text, e.g. "Bakı, Nəsimi, Yasamal"
    // FG-W6-01: -1 = inherit the business default, 0 = none, 1-99 = deposit %, 100 = full prepay; null = untouched.
    @jakarta.validation.constraints.DecimalMin("-1") @jakarta.validation.constraints.DecimalMax("100") BigDecimal depositPercent,
    // M-02: upper end of a RANGE price (price = the lower end); only with priceType RANGE, never below price.
    @PositiveOrZero(message = "priceMax cannot be negative") BigDecimal priceMax,
    // salon-hub combo form (serviceType COMBO): the services in order (null = leave the steps alone, empty =
    // no longer a combo) and the minutes to wait after each one (timeBetweenMinutes[i] after service i).
    @IdOf(PublicIdKind.SERVICE) @Size(max = 10) List<Long> comboServiceIds,
    @Size(max = 10) List<@jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(720) Integer> timeBetweenMinutes
) {
    /** The same request with the business taken from the URL path. */
    public ServiceCreateRequest withBusinessId(Long id) {
        return new ServiceCreateRequest(id, categoryId, name, description, durationMinutes, price, serviceType, color,
                imageUrl, priceType, staffIds, isVisible, mobileService, virtualAppointment, bookingInterval,
                paddingBefore, paddingAfter, processingDuring, processingAfter, availableFrom, availableTo,
                resourceTypeId, isClass, maxParticipants, questions, messageToClient, parallelClients, taxRate,
                staffOverrides, travelFee, serviceArea, depositPercent, priceMax, comboServiceIds, timeBetweenMinutes);
    }
}

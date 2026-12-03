package com.booksy.business.dto;

import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #72: typed body for {@code POST /api/businesses}. Defaults ({@code name ->
 * "My Business"}, the {@code address, city, country} assembly into a single
 * {@code address} column) are applied in {@link com.booksy.business.service.BusinessService}.
 * The owner falls back to the {@code X-User-Id} header when {@code ownerId} is absent.
 */
public record BusinessCreateRequest(
        @Positive @IdOf(PublicIdKind.USER) Long ownerId,
        @Size(max = 255) String name,
        /** Legacy single category (name or slug). Optional when {@code categories} is sent; one of the two is required. */
        @Size(max = 100) String category,
        @Size(max = 500) String address,
        @Size(max = 100) String city,
        @Size(max = 80) String country,
        @Size(max = 50) String phone,
        Double latitude,
        Double longitude,
        @Size(max = 20) String buildingNumber,
        @Size(max = 20) String apartmentNumber,
        @Size(max = 20) String zipCode,
        /** Category slugs, first = primary, 1..5 active catalog entries (V442). Wins over {@code category}. */
        @Size(max = 20) java.util.List<String> categories
) {
    public BusinessCreateRequest {
        buildingNumber = blankToNull(buildingNumber);
        apartmentNumber = blankToNull(apartmentNumber);
        zipCode = blankToNull(zipCode);
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    /** Before several categories existed. */
    public BusinessCreateRequest(Long ownerId, String name, String category, String address, String city, String country, String phone, Double latitude, Double longitude, String buildingNumber, String apartmentNumber, String zipCode) {
        this(ownerId, name, category, address, city, country, phone, latitude, longitude, buildingNumber, apartmentNumber, zipCode, null);
    }

    /** Before the address parts existed. */
    public BusinessCreateRequest(Long ownerId, String name, String category, String address, String city, String country, String phone, Double latitude, Double longitude) {
        this(ownerId, name, category, address, city, country, phone, latitude, longitude, null, null, null, null);
    }
}

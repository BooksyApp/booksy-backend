package com.booksy.business.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code PUT /api/businesses/{id}}. Every field is optional —
 * a null value leaves that column unchanged (the update is {@code COALESCE}-based).
 *
 * <p>#244/#308: {@code depositPercent} (0–100), {@code cancellationWindowHours} and
 * {@code lateCancellationFee} are the business's deposit + cancellation policy.
 *
 * <p>#6 (salon-hub): {@code city}, {@code country}, {@code latitude}, {@code longitude}
 * mirror {@link BusinessCreateRequest} — the registration wizard provisions a business
 * on signup (see {@code AuthService.register}) with just a name, then fills in the rest
 * via this endpoint; without these fields that location data had nowhere to go.
 * {@code city}/{@code country} fold into the single {@code address} column the same way
 * {@code BusinessService.createBusiness} does, and only when {@code address} is also
 * present in the same request — a bare {@code city} with no {@code address} is dropped
 * rather than silently overwriting a previously-assembled address with just a city name.
 */
public record BusinessUpdateRequest(
        @Size(max = 255) String name,
        @Size(max = 100) String category,
        @Size(max = 500) String address,
        @Size(max = 100) String city,
        @Size(max = 80) String country,
        @Size(max = 50) String phone,
        @Size(max = 255) String website,
        @Size(max = 2000) String description,
        Double latitude,
        Double longitude,
        @DecimalMin("0") @DecimalMax("100") BigDecimal depositPercent,
        @PositiveOrZero Integer cancellationWindowHours,
        @PositiveOrZero BigDecimal lateCancellationFee,
        /**
         * customer-app #4: the salon's own photo. A URL, not an upload — there is no file
         * storage in this system yet, and a salon pasting a link to an image they already
         * host beats every salon in the app sharing one stock photo. Empty string clears
         * it (COALESCE means null only leaves the column alone).
         */
        @Size(max = 1000) String coverImageUrl,
        /**
         * #215 read currency and tax_rate back and no request could set them, so the two
         * numbers every price and every receipt depend on were fixed at whatever signup
         * happened to write. Setup listed "Tax Settings" with nothing behind it.
         */
        @Size(max = 3) String currency,
        @DecimalMin("0") @DecimalMax("100") BigDecimal taxRate,
        /**
         * Branding. Setup listed "Logo & Colors" and "Receipt Design" with nothing behind
         * them. The logo is a URL rather than an upload for the same reason the cover
         * photo is (V74): this system has no file storage. Empty string clears each.
         */
        @Size(max = 1000) String logoUrl,
        @Size(max = 9) String brandColor,
        @Size(max = 2000) String receiptFooter,
        /**
         * Booking policy. A salon closing for a month, or one that only takes bookings by
         * phone, had no way to stop the app taking them — short of deleting its services.
         * The notice and horizon were constants in the availability calculation, which is
         * wrong for both a barber who can take someone in ten minutes and a spa that needs
         * a day to prepare a room.
         */
        Boolean onlineBookingEnabled,
        @PositiveOrZero Integer minBookingNoticeMinutes,
        @PositiveOrZero Integer maxBookingDaysAhead,
        /** What the till offers: any of CASH, CARD, ONLINE. */
        @Size(max = 200) String acceptedPaymentMethods,
        /** FG-W3-08: ticked health and safety practices (comma-separated codes), null leaves them. */
        @Size(max = 255) String healthSafety,
        /** FG-W3-08: free-text health and safety note, '' clears it. */
        @Size(max = 2000) String healthSafetyNote,
        /** How "no preference" bookings are handed out: FAIR_EARNINGS (default), ROUND_ROBIN or PRIORITY. */
        @jakarta.validation.constraints.Pattern(regexp = "FAIR_EARNINGS|ROUND_ROBIN|PRIORITY") String staffAssignmentMode,
        /** Two different masters may work on one customer at the same time. */
        Boolean allowParallelServices,
        /** Address parts shown by the Business app. null = untouched, '' = clear. */
        @Size(max = 20) String buildingNumber,
        @Size(max = 20) String apartmentNumber,
        @Size(max = 20) String zipCode,
        /** Category slugs, first = primary, 1..5 (V442). null = untouched. Wins over {@code category}. */
        @Size(max = 20) java.util.List<String> categories
) {
    /** Trim; null stays null (untouched), blank becomes '' (clears the column). */
    public BusinessUpdateRequest {
        buildingNumber = trimKeepEmpty(buildingNumber);
        apartmentNumber = trimKeepEmpty(apartmentNumber);
        zipCode = trimKeepEmpty(zipCode);
        country = trimKeepEmpty(country);
    }

    private static String trimKeepEmpty(String v) {
        return v == null ? null : v.trim();
    }

    /** Before the address parts existed. */
    public BusinessUpdateRequest(String name, String category, String address, String city, String country, String phone, String website, String description, Double latitude, Double longitude, BigDecimal depositPercent, Integer cancellationWindowHours, BigDecimal lateCancellationFee, String coverImageUrl, String currency, BigDecimal taxRate, String logoUrl, String brandColor, String receiptFooter, Boolean onlineBookingEnabled, Integer minBookingNoticeMinutes, Integer maxBookingDaysAhead, String acceptedPaymentMethods, String healthSafety, String healthSafetyNote, String staffAssignmentMode, Boolean allowParallelServices) {
        this(name, category, address, city, country, phone, website, description, latitude, longitude, depositPercent, cancellationWindowHours, lateCancellationFee, coverImageUrl, currency, taxRate, logoUrl, brandColor, receiptFooter, onlineBookingEnabled, minBookingNoticeMinutes, maxBookingDaysAhead, acceptedPaymentMethods, healthSafety, healthSafetyNote, staffAssignmentMode, allowParallelServices, null, null, null, null);
    }

    /** Before the assignment settings existed: callers that do not set them. */
    public BusinessUpdateRequest(String name, String category, String address, String city, String country, String phone, String website, String description, Double latitude, Double longitude, BigDecimal depositPercent, Integer cancellationWindowHours, BigDecimal lateCancellationFee, String coverImageUrl, String currency, BigDecimal taxRate, String logoUrl, String brandColor, String receiptFooter, Boolean onlineBookingEnabled, Integer minBookingNoticeMinutes, Integer maxBookingDaysAhead, String acceptedPaymentMethods, String healthSafety, String healthSafetyNote) {
        this(name, category, address, city, country, phone, website, description, latitude, longitude, depositPercent, cancellationWindowHours, lateCancellationFee, coverImageUrl, currency, taxRate, logoUrl, brandColor, receiptFooter, onlineBookingEnabled, minBookingNoticeMinutes, maxBookingDaysAhead, acceptedPaymentMethods, healthSafety, healthSafetyNote, null, null, null, null, null, null);
    }

    /** Before several categories existed. */
    public BusinessUpdateRequest(String name, String category, String address, String city, String country, String phone, String website, String description, Double latitude, Double longitude, BigDecimal depositPercent, Integer cancellationWindowHours, BigDecimal lateCancellationFee, String coverImageUrl, String currency, BigDecimal taxRate, String logoUrl, String brandColor, String receiptFooter, Boolean onlineBookingEnabled, Integer minBookingNoticeMinutes, Integer maxBookingDaysAhead, String acceptedPaymentMethods, String healthSafety, String healthSafetyNote, String staffAssignmentMode, Boolean allowParallelServices, String buildingNumber, String apartmentNumber, String zipCode) {
        this(name, category, address, city, country, phone, website, description, latitude, longitude, depositPercent, cancellationWindowHours, lateCancellationFee, coverImageUrl, currency, taxRate, logoUrl, brandColor, receiptFooter, onlineBookingEnabled, minBookingNoticeMinutes, maxBookingDaysAhead, acceptedPaymentMethods, healthSafety, healthSafetyNote, staffAssignmentMode, allowParallelServices, buildingNumber, apartmentNumber, zipCode, null);
    }
}

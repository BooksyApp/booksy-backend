package com.booksy.booking.dto;

import java.util.List;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code POST /api/customer/bookings}, replacing the raw
 * {@code Map<String,Object>}. #131: businessId / serviceId must be present and &gt; 0.
 * staffId is optional — null or &lt;= 0 means "no preference", and
 * {@link com.booksy.booking.service.CustomerBookingService} auto-assigns a staff
 * member. Date / time strings are parsed in the service via
 * {@link com.booksy.util.TimeParsing} (#140), so a bad value is still a 400.
 *
 * <p>#272: {@code addonIds} — optional extras selected alongside the service. Each
 * one's price is added to the appointment total and its duration extends the booked
 * slot (an addon CRUD API existed but nothing in booking ever consulted it before).
 *
 * <p>#306: {@code locale} — the client's preferred language for notifications about
 * this booking (e.g. "en", "es"). Optional; null/unsupported normalizes to "en" via
 * {@link com.booksy.util.LocaleSupport}. Stored on the appointment so later
 * async events (a reminder, a cancellation) still render in the right language.
 *
 * <p>#302: {@code depositSuccessUrl}/{@code depositCancelUrl} — redirect targets for
 * the Stripe Checkout session created when this service requires a deposit; ignored
 * when it doesn't. Sanitised the same way as the existing payment checkout (#39).
 */
public record CustomerBookingCreateRequest(
        @NotNull(message = "businessId is required") @Positive(message = "businessId must be a positive integer") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @NotNull(message = "serviceId is required") @Positive(message = "serviceId must be a positive integer") @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Long serviceId,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Integer staffId,
        @Size(max = 255) String clientName,
        String appointmentDate,
        String startTime,
        String endTime,
        @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.ADDON) List<Long> addonIds,
        String locale,
        String depositSuccessUrl,
        String depositCancelUrl,
        /**
         * customer-app: a promo code the customer entered when booking. Validated at
         * booking time so they are not told at the till that it does not apply, stored on
         * the appointment, and applied by the payment that settles this visit (#303).
         */
        @Size(max = 40) String promoCode,
        /**
         * A note from the customer, taken at booking time — an allergy, a reference photo
         * they will bring, "running 5 minutes late". It reaches the salon on the
         * appointment; without it the customer had to phone to say anything at all.
         */
        @Size(max = 1000) String notes,
        /**
         * How the customer intends to pay: SALON, GIFT_CARD or WALLET. The till still
         * settles the bill; knowing beforehand is what stops a cashier discovering at the
         * counter that the customer meant to use points or a card they were given.
         */
        @Size(max = 16) String paymentPreference,
        @Size(max = 32) String giftCardCode,
        /** UX-2: the slot hold this booking was made from; used up by the booking. */
        @Size(max = 64) String holdId,
        /** UX-2: the browser's hold key; its own hold never blocks it, anyone else's does. */
        @Size(max = 64) String holderKey,
        /**
         * UX-26: loyalty points to spend on this booking (100 points = 1.00 off). Checked against
         * the balance at this salon and taken off it now; the till applies them at checkout and
         * a cancellation gives them back.
         */
        @PositiveOrZero Long pointsToUse,
        /** Answers to the service's questions, matched on the question text. */
        @jakarta.validation.Valid @Size(max = 10) List<BookingAnswer> answers,
        // R02: where the customer came from (web_marketplace | web_link | qr). Untrusted: only
        // allowlisted values are stored (BookingSources), anything else is recorded as "web".
        @Size(max = 32) String source,
        /** FG-W3-02: where a mobile (at-home) service is delivered; required when the service is mobile. */
        @Size(max = 500) String clientAddress) {

    public CustomerBookingCreateRequest(
            Long businessId, Long serviceId, Integer staffId, String clientName, String appointmentDate,
            String startTime, String endTime, List<Long> addonIds, String locale, String depositSuccessUrl,
            String depositCancelUrl, String promoCode, String notes, String paymentPreference,
            String giftCardCode, String holdId, String holderKey, Long pointsToUse, List<BookingAnswer> answers) {
        this(businessId, serviceId, staffId, clientName, appointmentDate, startTime, endTime, addonIds, locale,
                depositSuccessUrl, depositCancelUrl, promoCode, notes, paymentPreference, giftCardCode, holdId,
                holderKey, pointsToUse, answers, null, null);
    }

    /** The shape before UX-26 — every call that does not spend points. */
    public CustomerBookingCreateRequest(
            Long businessId, Long serviceId, Integer staffId, String clientName, String appointmentDate,
            String startTime, String endTime, List<Long> addonIds, String locale, String depositSuccessUrl,
            String depositCancelUrl, String promoCode, String notes, String paymentPreference,
            String giftCardCode, String holdId, String holderKey) {
        this(businessId, serviceId, staffId, clientName, appointmentDate, startTime, endTime, addonIds, locale,
                depositSuccessUrl, depositCancelUrl, promoCode, notes, paymentPreference, giftCardCode, holdId,
                holderKey, null, null, null, null);
    }

    /** The shape before questions — every call that carries no answers. */
    public CustomerBookingCreateRequest(
            Long businessId, Long serviceId, Integer staffId, String clientName, String appointmentDate,
            String startTime, String endTime, List<Long> addonIds, String locale, String depositSuccessUrl,
            String depositCancelUrl, String promoCode, String notes, String paymentPreference,
            String giftCardCode, String holdId, String holderKey, Long pointsToUse) {
        this(businessId, serviceId, staffId, clientName, appointmentDate, startTime, endTime, addonIds, locale,
                depositSuccessUrl, depositCancelUrl, promoCode, notes, paymentPreference, giftCardCode, holdId,
                holderKey, pointsToUse, null);
    }
}

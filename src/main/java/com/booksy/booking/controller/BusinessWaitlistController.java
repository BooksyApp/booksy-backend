package com.booksy.booking.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.WaitlistService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * salon-hub #45: the waitlist was reachable only through {@code /api/customer/waitlist},
 * where every read is scoped to the authenticated customer. A salon had no way to see who
 * was waiting on it, so the feature was invisible to the only people who could act on it —
 * and the notify-on-cancellation path fired at clients nobody in the business knew existed.
 *
 * Separate controller rather than another mapping on WaitlistController: that one is
 * customer-authenticated end to end, and mixing a business-scoped read into it would put
 * two different authorisation models in one class.
 */
@RestController
@RequestMapping("/api/waitlist")
public class BusinessWaitlistController {

    /** Admin switches (feature_flags): switched off = 403 FEATURE_DISABLED; the clients hide the feature. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final WaitlistService service;

    public BusinessWaitlistController(WaitlistService service) {
        this.service = service;
    }

    /** Everyone waiting on this business, newest first. Tenant-scoped by the /api filter. */
    @GetMapping("/business/{businessId}")
    public List<java.util.Map<String, Object>> listForBusiness(@PathVariable Long businessId) {
        requireFeature("waitlist", businessId);
        return service.listForBusinessDetailed(businessId);
    }

    public record AddRequest(
            @IdOf(PublicIdKind.SERVICE) Long serviceId, @IdOf(PublicIdKind.STAFF) Long staffId,
            String clientName, String clientEmail, String clientPhone,
            java.time.LocalDate preferredDate, java.time.LocalDate preferredEndDate,
            List<String> timeOfDay, java.time.LocalTime preferredTime) {}

    /** The salon adds a waiting client by hand (a phone call, a walk-in). */
    @org.springframework.web.bind.annotation.PostMapping("/business/{businessId}")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public java.util.Map<String, Object> add(@PathVariable Long businessId,
                                             @org.springframework.web.bind.annotation.RequestBody AddRequest body) {
        requireFeature("waitlist", businessId);
        var saved = service.addBySalon(businessId, new WaitlistService.SalonAdd(body.serviceId(), body.staffId(),
                body.clientName(), body.clientEmail(), body.clientPhone(), body.preferredDate(),
                body.preferredEndDate(), body.timeOfDay(), body.preferredTime()));
        return java.util.Map.of("id", saved.getId());
    }

    /** Take someone off the list — they booked elsewhere, or are no longer waiting. */
    @org.springframework.web.bind.annotation.DeleteMapping("/business/{businessId}/{id}")
    @org.springframework.web.bind.annotation.ResponseStatus(
            org.springframework.http.HttpStatus.NO_CONTENT)
    public void remove(@PathVariable Long businessId, @PathVariable @IdOf(PublicIdKind.WAITLIST_ENTRY) Long id) {
        requireFeature("waitlist", businessId);
        service.removeForBusiness(businessId, id);
    }

    public record AutoNotifyRequest(boolean autoNotify) {}

    /** Turn automatic "a slot opened" messages on or off for one waiting client. */
    @org.springframework.web.bind.annotation.PatchMapping("/business/{businessId}/{id}")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void update(@PathVariable Long businessId, @PathVariable @IdOf(PublicIdKind.WAITLIST_ENTRY) Long id,
                       @org.springframework.web.bind.annotation.RequestBody AutoNotifyRequest body) {
        requireFeature("waitlist", businessId);
        service.setAutoNotify(businessId, id, body.autoNotify());
    }

    public record OfferRequest(List<OfferItem> slots) {}

    public record OfferItem(@IdOf(PublicIdKind.STAFF) Long staffId, java.time.LocalDate date, java.time.LocalTime startTime) {}

    /** "Boş vaxt təklif et": send the client 1-3 concrete times. */
    @org.springframework.web.bind.annotation.PostMapping("/business/{businessId}/{id}/offer")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void offer(@PathVariable Long businessId, @PathVariable @IdOf(PublicIdKind.WAITLIST_ENTRY) Long id,
                      @org.springframework.web.bind.annotation.RequestBody OfferRequest body) {
        requireFeature("waitlist", businessId);
        service.offerSlots(businessId, id, body.slots() == null ? null
                : body.slots().stream().map(s -> new WaitlistService.OfferSlot(s.staffId(), s.date(), s.startTime())).toList());
    }
}

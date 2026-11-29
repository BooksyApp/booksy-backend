package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.dto.BasketRequests;
import com.booksy.booking.service.BasketPlanner;
import com.booksy.booking.service.BasketSearchService;
import com.booksy.booking.service.ClientService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** One combined time search for several services, each with its own master or "any". */
@com.booksy.platform.ids.api.IdsOut(PublicIdKind.BUSINESS)
@RestController
@RequiredArgsConstructor
public class PublicBasketController {

    private final BasketSearchService search;
    private final ClientService clientService;
    private final com.booksy.booking.api.BookingRefs bookingRefs;
    private final com.booksy.booking.service.CustomerBookingService customerBookings;

    @PostMapping("/api/public/studios/{studioId}/basket/slots")
    public Map<String, Object> slots(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @RequestBody @Valid BasketRequests.Slots body,
            Authentication auth) {
        boolean team = auth != null && auth.isAuthenticated() && clientService.isTeamMember(studioId, auth.getName());
        boolean vip = team || (auth != null && auth.isAuthenticated() && clientService.isVipClient(studioId, auth.getName()));
        List<BasketPlanner.Item> items = body.items().stream()
                .map(i -> new BasketPlanner.Item(i.serviceId(),
                        i.staffId() == null || i.staffId() <= 0 ? null : i.staffId().longValue()))
                .toList();
        java.util.Set<Long> own = ownRows(studioId, body.excludeBookingId(), auth);
        if (!own.isEmpty()) com.booksy.booking.service.AvailabilityCalculationService.IGNORED_APPOINTMENTS.set(own);
        try {
            return search.slots(studioId, com.booksy.util.TimeParsing.parseDate(body.date(), "date"), items,
                    body.holderKey(), vip, team);
        } finally {
            if (!own.isEmpty()) com.booksy.booking.service.AvailabilityCalculationService.IGNORED_APPOINTMENTS.remove();
        }
    }

    /** The same search for a strip of up to 31 days in one request: {@code { days: [{ date, slots }] }}. */
    @PostMapping("/api/public/studios/{studioId}/basket/slots/range")
    public Map<String, Object> slotsRange(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @RequestBody @Valid BasketRequests.SlotsRange body,
            Authentication auth) {
        boolean team = auth != null && auth.isAuthenticated() && clientService.isTeamMember(studioId, auth.getName());
        boolean vip = team || (auth != null && auth.isAuthenticated() && clientService.isVipClient(studioId, auth.getName()));
        List<BasketPlanner.Item> items = body.items().stream()
                .map(i -> new BasketPlanner.Item(i.serviceId(),
                        i.staffId() == null || i.staffId() <= 0 ? null : i.staffId().longValue()))
                .toList();
        java.util.Set<Long> own = ownRows(studioId, body.excludeBookingId(), auth);
        if (!own.isEmpty()) com.booksy.booking.service.AvailabilityCalculationService.IGNORED_APPOINTMENTS.set(own);
        try {
            return search.slotsRange(studioId, com.booksy.util.TimeParsing.parseDate(body.from(), "from"), body.days(),
                    items, body.holderKey(), vip, team);
        } finally {
            if (!own.isEmpty()) com.booksy.booking.service.AvailabilityCalculationService.IGNORED_APPOINTMENTS.remove();
        }
    }

    /**
     * m-12: the live rows of the visit being moved (or just that booking when it has no visit), for the booking's own
     * customer or the salon's team only. An unknown, foreign or unauthorised reference is silently ignored.
     */
    private java.util.Set<Long> ownRows(long studioId, String excludeBookingId, Authentication auth) {
        if (excludeBookingId == null || excludeBookingId.isBlank() || auth == null || !auth.isAuthenticated()) {
            return java.util.Set.of();
        }
        try {
            Long id = bookingRefs.resolveOrNull(excludeBookingId);
            return id == null ? java.util.Set.of() : customerBookings.ownRowsToIgnore(studioId, id, auth.getName());
        } catch (RuntimeException e) {
            return java.util.Set.of();
        }
    }

    private final com.booksy.booking.service.SlotHoldService holds;

    /** Hold every part of the chosen chain (the planner's masters) for five minutes while the customer confirms. */
    @PostMapping("/api/public/studios/{studioId}/basket/holds")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public Map<String, Object> hold(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @RequestBody @Valid BasketRequests.Hold body,
            Authentication auth) {
        boolean vip = auth != null && auth.isAuthenticated() && clientService.isVipClient(studioId, auth.getName());
        List<BasketPlanner.Item> items = body.items().stream()
                .map(i -> new BasketPlanner.Item(i.serviceId(),
                        i.staffId() == null || i.staffId() <= 0 ? null : i.staffId().longValue()))
                .toList();
        Object[] r = holds.holdBasket(studioId, items, com.booksy.util.TimeParsing.parseDate(body.date(), "date"),
                com.booksy.util.TimeParsing.parseTime(body.startTime(), "startTime"), body.holderKey(), vip);
        var hr = (com.booksy.booking.service.SlotHoldService.HoldResult) r[0];
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("holdId", hr.holdId().toString());
        out.put("expiresAt", hr.expiresAt());
        return out;
    }
}

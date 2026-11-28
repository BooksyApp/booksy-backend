package com.booksy.booking.controller;

import java.time.LocalDate;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.dto.DailySlots;
import com.booksy.booking.dto.ServiceAvailability;
import com.booksy.booking.service.AvailabilityCache;
import com.booksy.booking.service.AvailabilityCalculationService;
import com.booksy.booking.service.ClientService;
import com.booksy.booking.service.CustomerBookingService;
import com.booksy.booking.service.SlotHoldService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

// Public availability + real slot endpoints for the customer app.
@com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, keys = {@com.booksy.platform.ids.api.IdsOut.Key(name = "availableMasterIds", kind = com.booksy.platform.ids.api.PublicIdKind.STAFF), @com.booksy.platform.ids.api.IdsOut.Key(name = "masterId", kind = com.booksy.platform.ids.api.PublicIdKind.STAFF)}, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "availableMasters", kind = com.booksy.platform.ids.api.PublicIdKind.STAFF)})
@RestController
@RequestMapping("/api/public/studios/{studioId}/services/{serviceId}")
@RequiredArgsConstructor
@Slf4j
public class PublicAvailabilityController {

    private final AvailabilityCalculationService availabilityService;
    private final ClientService clientService;
    // Read paths only: answers keyed by the salon's availability version (V134). Booking
    // itself re-checks live data (requireOfferedSlot + the guarded insert).
    private final AvailabilityCache availabilityCache;
    // FG-W4-06: the slot's final price (peak surcharge) is quoted the same way the booking is priced.
    private final CustomerBookingService customerBookingService;
    // A waiting client told "a slot opened" sees that held slot as free (see SlotHoldService.holderKeyFor).
    private final SlotHoldService slotHolds;
    // Add-on ids arrive as public UUIDs (or plain numbers); a list param is not covered by @IdOf.
    private final com.booksy.platform.ids.api.PublicIds publicIds;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    /**
     * The minutes the selected add-ons add, computed here exactly as the booking does, so a listed time
     * is one the booking accepts. Unknown or foreign ids count nothing (the booking itself 400s on them).
     */
    private int addonMinutes(int studioId, java.util.List<String> addonIds) {
        if (addonIds == null || addonIds.isEmpty()) return 0;
        java.util.List<Long> ids = new java.util.ArrayList<>();
        for (String raw : addonIds) {
            if (raw == null || raw.isBlank()) continue;
            for (String part : raw.split(",")) {
                com.booksy.platform.ids.api.IdRef ref = com.booksy.platform.ids.api.IdRef.parse(part.trim());
                if (ref == null) continue;
                if (ref.isUuid()) {
                    publicIds.find(PublicIdKind.ADDON, ref.uuid()).ifPresent(ids::add);
                } else {
                    ids.add(ref.numeric());
                }
            }
        }
        return availabilityService.addonMinutes(studioId, ids);
    }

    /** Coarse per-date availability over the next {@code daysAhead} days. */
    @GetMapping("/availability")
    public ResponseEntity<ServiceAvailability> getServiceAvailability(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) int studioId,
            @PathVariable @IdOf(PublicIdKind.SERVICE) int serviceId,
            @RequestParam(defaultValue = "30") int daysAhead) {

        log.info("Availability request: studioId={}, serviceId={}, daysAhead={}", studioId, serviceId, daysAhead);
        try {
            return ResponseEntity.ok(availabilityService.calculateServiceAvailability(studioId, serviceId, daysAhead));
        } catch (Exception e) {
            log.error("Availability failed studioId={} serviceId={}: {}", studioId, serviceId, e.toString());
            return ResponseEntity.ok(ServiceAvailability.empty());
        }
    }

    /**
     * customer-app: which staff members can actually take this service on this date, and
     * when each one is next free.
     *
     * The staff picker listed everyone and let a customer choose someone with no free
     * slot at all, so the choice looked accepted and the next screen came back empty with
     * no explanation. Per-staff slots were already computable — calculateDailySlots takes
     * a staffId — but nothing exposed the answer for the whole team at once, so the app
     * had no way to ask before the customer had already committed to a person.
     *
     * Scans forward day by day per staff member and stops at the first date with a slot,
     * so the app can say "next free Tuesday 09:30" instead of just grey-ing someone out.
     */
    @GetMapping("/staff-availability")
    public ResponseEntity<java.util.List<java.util.Map<String, Object>>> getStaffAvailability(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) int studioId,
            @PathVariable @IdOf(PublicIdKind.SERVICE) int serviceId,
            @RequestParam String date,
            @RequestParam(defaultValue = "14") int daysAhead,
            @RequestParam(defaultValue = "0") int extraMinutes,
            @RequestParam(required = false) java.util.List<String> addonIds) {

        LocalDate day = LocalDate.parse(date);
        int horizon = Math.max(1, Math.min(daysAhead, 30));   // a scan, so bound it
        try {
            // Same length as the slot list and the booking: the chain's extra minutes plus the add-ons.
            int extra = Math.max(0, Math.min(extraMinutes + addonMinutes(studioId, addonIds), 720));
            return ResponseEntity.ok(availabilityCache.getOrCompute(studioId,
                    "staff:" + serviceId + ":" + day + ":" + horizon + ":" + extra,
                    new com.fasterxml.jackson.core.type.TypeReference<java.util.List<java.util.Map<String, Object>>>() {},
                    () -> staffAvailability(studioId, serviceId, day, horizon, extra)));
        } catch (Exception e) {
            log.error("Staff availability failed studioId={} serviceId={} date={}: {}",
                    studioId, serviceId, date, e.toString());
            // An empty list means "we could not work it out"; the app keeps every staff
            // member selectable rather than blocking a booking on our own failure.
            return ResponseEntity.ok(java.util.List.of());
        }
    }

    private java.util.List<java.util.Map<String, Object>> staffAvailability(
            int studioId, int serviceId, LocalDate day, int horizon, int extra) {
        java.util.List<java.util.Map<String, Object>> out = new java.util.ArrayList<>();
        for (com.booksy.booking.dto.AvailableMaster member :
                availabilityService.staffForService(studioId, serviceId)) {
            Integer staffId = member.getId();
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("staffId", staffId);
            row.put("fullName", member.getName());

            java.util.List<String> today = availabilityService
                    .calculateDailySlots(studioId, serviceId, day, staffId, extra).getAvailableSlots();
            row.put("available", !today.isEmpty());
            row.put("firstSlot", today.isEmpty() ? null : today.get(0));
            row.put("slotCount", today.size());

            if (today.isEmpty()) {
                for (int i = 1; i <= horizon; i++) {
                    LocalDate next = day.plusDays(i);
                    java.util.List<String> slots = availabilityService
                            .calculateDailySlots(studioId, serviceId, next, staffId, extra).getAvailableSlots();
                    if (!slots.isEmpty()) {
                        row.put("nextAvailableDate", next.toString());
                        row.put("nextAvailableTime", slots.get(0));
                        break;
                    }
                }
            }
            out.add(row);
        }
        return out;
    }

    /** Real bookable start times (HH:mm) for a single date, optionally one staff member. */
    @GetMapping("/slots")
    public ResponseEntity<DailySlots> getDailySlots(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) int studioId,
            @PathVariable @IdOf(PublicIdKind.SERVICE) int serviceId,
            @RequestParam String date,
            @RequestParam(required = false) @IdOf(PublicIdKind.STAFF) Integer staffId,
            @RequestParam(defaultValue = "0") int extraMinutes,
            // The selected add-ons (public ids, repeated or comma-separated): their minutes are added here,
            // so the app no longer has to fold them into extraMinutes itself.
            @RequestParam(required = false) java.util.List<String> addonIds,
            // UX-2: the browser's hold key — its own slot hold shows as free, others' as busy.
            @RequestParam(required = false) String holderKey,
            // m-12: the booking being rescheduled (public id): its own time is not busy. Honoured only for the
            // booking's own customer or the salon's team; anyone else gets the ordinary answer.
            @RequestParam(required = false) String excludeBookingId,
            Authentication auth) {

        LocalDate day = LocalDate.parse(date);
        java.util.Set<Long> own = java.util.Set.of();
        try {
            Long movingId = bookingRefs.resolveOrNull(excludeBookingId);
            if (movingId != null && auth != null && auth.isAuthenticated()
                    && customerBookingService.mayMoveBooking(studioId, movingId, auth.getName())) {
                own = java.util.Set.of(movingId);
            }
        } catch (RuntimeException e) {
            own = java.util.Set.of();   // an unknown reference simply means no exclusion
        }
        final boolean excluding = !own.isEmpty();
        if (excluding) AvailabilityCalculationService.IGNORED_APPOINTMENTS.set(own);
        int extra = Math.max(0, Math.min(extraMinutes + addonMinutes(studioId, addonIds), 720));
        if (auth != null && auth.isAuthenticated()) {
            holderKey = slotHolds.holderKeyFor(studioId, auth.getName(), holderKey);
        }
        log.info("Slots request: studioId={}, serviceId={}, date={}, staffId={}", studioId, serviceId, date, staffId);
        try {
            // FG-W4-03: a VIP client (the salon's own flag) may book inside the minimum notice.
            // The salon's own team (owner, staff) books walk-ins on the spot: no minimum notice either.
            boolean vip = auth != null && auth.isAuthenticated()
                    && (clientService.isVipClient(studioId, auth.getName())
                            || clientService.isTeamMember(studioId, auth.getName()));
            var slots = vip || excluding
                    ? availabilityService.calculateDailySlots(studioId, serviceId, day, staffId, extra, holderKey, vip)
                    : availabilityCache.dailySlots(studioId, serviceId, day, staffId, extra, holderKey);
            // An empty day says where the next free one is (two weeks ahead at most), so the app can offer it.
            if (slots != null && (slots.getAvailableSlots() == null || slots.getAvailableSlots().isEmpty())) {
                for (int d = 1; d <= 14; d++) {
                    LocalDate next = day.plusDays(d);
                    var ds = vip || excluding
                            ? availabilityService.calculateDailySlots(studioId, serviceId, next, staffId, extra, holderKey, vip)
                            : availabilityCache.dailySlots(studioId, serviceId, next, staffId, extra, holderKey);
                    if (ds != null && ds.getAvailableSlots() != null && !ds.getAvailableSlots().isEmpty()) {
                        slots.setNextAvailableDate(next.toString());
                        break;
                    }
                }
            }
            // FG-W4-06: the peak percent and each slot's final price, when the service has peak rules.
            return ResponseEntity.ok(customerBookingService.withPeakPricing(studioId, serviceId, day, staffId, slots));
        } catch (Exception e) {
            log.error("Slots failed studioId={} serviceId={} date={}: {}", studioId, serviceId, date, e.toString());
            return ResponseEntity.ok(DailySlots.empty(serviceId, date, 60));
        } finally {
            if (excluding) AvailabilityCalculationService.IGNORED_APPOINTMENTS.remove();
        }
    }
}

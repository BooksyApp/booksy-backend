package com.booksy.platform.admin;

import java.util.List;
import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.api.BookingRefs;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Back-office list pages: booking day counts, stale confirmed bookings, booking timeline, team-member week,
 * invite resend and salon reminder. Access levels are enforced by AdminAccessInterceptor: reads follow the
 * existing /bookings rules; /staff/** and every POST here are FULL admins only. Ids in the payloads are public UUIDs.
 */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminListsController {

    private final AdminListsService lists;
    private final BookingRefs bookingRefs;

    public AdminListsController(AdminListsService lists, BookingRefs bookingRefs) {
        this.lists = lists;
        this.bookingRefs = bookingRefs;
    }

    @GetMapping("/bookings/daily")
    public List<Map<String, Object>> daily(@RequestParam String from, @RequestParam String to,
                                           @RequestParam(required = false) @IdOf(PublicIdKind.BUSINESS) Long businessId,
                                           @RequestParam(defaultValue = "false") boolean includeTest) {
        return lists.bookingsDaily(from, to, businessId, includeTest);
    }

    @GetMapping("/bookings/stale-confirmed")
    public List<Map<String, Object>> stale(@RequestParam(defaultValue = "50") int limit,
                                           @RequestParam(defaultValue = "false") boolean includeTest) {
        return lists.staleConfirmed(limit, includeTest);
    }

    /** {events:[{at,kind,text,by}], notes:[...]} */
    @GetMapping("/bookings/{publicId}/events")
    public Map<String, Object> events(@PathVariable String publicId) {
        return lists.bookingEvents(bookingRefs.resolve(publicId));
    }

    @GetMapping("/staff/{publicId}/week")
    public Map<String, Object> week(@PathVariable("publicId") @IdOf(PublicIdKind.STAFF) long staffId) {
        return lists.staffWeek(staffId);
    }

    @PostMapping("/staff/{publicId}/invite/resend")
    public Map<String, Object> resendInvite(Authentication auth,
                                            @PathVariable("publicId") @IdOf(PublicIdKind.STAFF) long staffId) {
        return lists.resendStaffInvite(actor(auth), staffId);
    }

    @PostMapping("/businesses/{publicId}/remind")
    public Map<String, Object> remind(Authentication auth,
                                      @PathVariable("publicId") @IdOf(PublicIdKind.BUSINESS) long businessId,
                                      @RequestBody Map<String, Object> body) {
        Object note = body.get("note");
        return lists.remindSalon(actor(auth), businessId, String.valueOf(body.get("reason")),
                note == null ? null : String.valueOf(note));
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}

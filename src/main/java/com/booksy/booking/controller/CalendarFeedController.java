package com.booksy.booking.controller;

import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.CalendarFeedService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** #284: calendar sync — staff subscription feeds and single-appointment .ics downloads. */
@RestController
@RequestMapping("/api")
public class CalendarFeedController {

    private static final MediaType ICS = MediaType.parseMediaType("text/calendar;charset=UTF-8");

    private final CalendarFeedService calendarFeedService;
    private final com.booksy.booking.api.BookingRefs bookingRefs;
    private final com.booksy.platform.settings.IntegrationSwitches switches;

    public CalendarFeedController(CalendarFeedService calendarFeedService, com.booksy.booking.api.BookingRefs bookingRefs,
            com.booksy.platform.settings.IntegrationSwitches switches) {
        this.calendarFeedService = calendarFeedService;
        this.bookingRefs = bookingRefs;
        this.switches = switches;
    }

    /** Ops can switch the calendar feeds off in the integrations marketplace (both Google and Apple use the same feed). */
    private void requireCalendarOn() {
        if (!switches.enabled("google_calendar") && !switches.enabled("apple_calendar")) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        }
    }

    /** GET /api/calendar/staff/{staffId}/token — the subscribable feed URL (auth required to view it). */
    @GetMapping("/calendar/staff/{staffId}/token")
    public Map<String, String> getFeedUrl(Authentication auth, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId) {
        if (auth == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        }
        requireCalendarOn();
        String token = calendarFeedService.getOrCreateToken(staffId);
        return Map.of("token", token, "feedPath", "/api/calendar/feed/" + token + ".ics");
    }

    /** POST /api/calendar/staff/{staffId}/token/regenerate — a new feed URL; the old one stops working. */
    @PostMapping("/calendar/staff/{staffId}/token/regenerate")
    public Map<String, String> regenerateFeedUrl(Authentication auth, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId) {
        if (auth == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        }
        String token = calendarFeedService.regenerateToken(staffId);
        return Map.of("token", token, "feedPath", "/api/calendar/feed/" + token + ".ics");
    }

    /**
     * GET /api/calendar/feed/{token}.ics — the actual subscription URL a calendar app
     * (Google/Apple/Outlook "subscribe by URL") polls. Deliberately unauthenticated —
     * calendar apps can't send an Authorization header when polling a subscription;
     * the long random token IS the credential, same as Google Calendar's own
     * "secret address in iCal format".
     */
    @GetMapping(value = "/calendar/feed/{token}.ics", produces = "text/calendar;charset=UTF-8")
    public ResponseEntity<String> feed(@PathVariable String token) {
        requireCalendarOn();
        String ics = calendarFeedService.feedForToken(token);
        return ResponseEntity.ok().contentType(ICS).body(ics);
    }

    /** GET /api/customer/bookings/{id}/ics — "add to my calendar" for the customer's own booking. */
    @GetMapping(value = "/customer/bookings/{id}/ics", produces = "text/calendar;charset=UTF-8")
    public ResponseEntity<String> customerBookingIcs(Authentication auth, @PathVariable String id) {
        if (auth == null) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        }
        String ics = calendarFeedService.icsForCustomerAppointment(bookingRefs.resolve(id), auth.getName());
        return ResponseEntity.ok()
                .contentType(ICS)
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"appointment-" + id.trim() + ".ics\"")
                .body(ics);
    }
}

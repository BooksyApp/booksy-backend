package com.booksy.booking.controller;

import com.booksy.booking.dto.DailySlots;
import com.booksy.booking.dto.ServiceAvailability;
import com.booksy.booking.service.AvailabilityCalculationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

// Public availability + real slot endpoints for the customer app.
@RestController
@RequestMapping("/api/public/studios/{studioId}/services/{serviceId}")
@RequiredArgsConstructor
@Slf4j
public class PublicAvailabilityController {

    private final AvailabilityCalculationService availabilityService;

    /** Coarse per-date availability over the next {@code daysAhead} days. */
    @GetMapping("/availability")
    public ResponseEntity<ServiceAvailability> getServiceAvailability(
            @PathVariable int studioId,
            @PathVariable int serviceId,
            @RequestParam(defaultValue = "30") int daysAhead) {

        log.info("Availability request: studioId={}, serviceId={}, daysAhead={}", studioId, serviceId, daysAhead);
        try {
            return ResponseEntity.ok(availabilityService.calculateServiceAvailability(studioId, serviceId, daysAhead));
        } catch (Exception e) {
            log.error("Availability failed studioId={} serviceId={}: {}", studioId, serviceId, e.toString());
            return ResponseEntity.ok(ServiceAvailability.empty());
        }
    }

    /** Real bookable start times (HH:mm) for a single date, optionally one staff member. */
    @GetMapping("/slots")
    public ResponseEntity<DailySlots> getDailySlots(
            @PathVariable int studioId,
            @PathVariable int serviceId,
            @RequestParam String date,
            @RequestParam(required = false) Integer staffId) {

        LocalDate day = LocalDate.parse(date);
        log.info("Slots request: studioId={}, serviceId={}, date={}, staffId={}", studioId, serviceId, date, staffId);
        try {
            return ResponseEntity.ok(availabilityService.calculateDailySlots(studioId, serviceId, day, staffId));
        } catch (Exception e) {
            log.error("Slots failed studioId={} serviceId={} date={}: {}", studioId, serviceId, date, e.toString());
            return ResponseEntity.ok(DailySlots.empty(serviceId, date, 60));
        }
    }
}

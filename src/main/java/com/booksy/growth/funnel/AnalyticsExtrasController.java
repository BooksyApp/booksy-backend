package com.booksy.growth.funnel;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Wow v2 analytics reads (FULL admins only: /analytics/** in AdminAccess). range = 1 | 7 | 30 days ending today (Baku). */
@RestController
@RequestMapping("/api/admin/analytics")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsExtrasController {

    private final AnalyticsExtrasService extras;

    public AnalyticsExtrasController(AnalyticsExtrasService extras) {
        this.extras = extras;
    }

    private static AnalyticsRange window(Integer range, LocalDate from, LocalDate to) {
        try {
            return AnalyticsRange.of(range == null && from == null ? Integer.valueOf(7) : range, from, to);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tarix aralığı yanlışdır: " + e.getMessage());
        }
    }

    @GetMapping("/searches")
    public Map<String, Object> searches(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return extras.searches(window(range, from, to), includeTest);
    }

    @GetMapping("/devices-mix")
    public Map<String, Object> devicesMix(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return extras.devicesMix(window(range, from, to), includeTest);
    }

    @GetMapping("/sessions")
    public Map<String, Object> sessions(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return extras.sessions(window(range, from, to), includeTest);
    }

    @GetMapping("/top-salons")
    public List<Map<String, Object>> topSalons(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "10") int limit,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return extras.topSalons(window(range, from, to), limit, includeTest);
    }

    @GetMapping("/bookings")
    public Map<String, Object> bookings(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return extras.bookings(window(range, from, to), includeTest);
    }
}

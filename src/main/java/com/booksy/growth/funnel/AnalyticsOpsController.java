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

/**
 * Wow v2 analytics, money and operations counts (FULL admins only: /analytics/** in AdminAccess).
 * range = 1 | 7 | 30 days ending today (Baku) or from/to; includeTest=false hides test salons and accounts.
 */
@RestController
@RequestMapping("/api/admin/analytics")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsOpsController {

    private final AnalyticsOpsService ops;

    public AnalyticsOpsController(AnalyticsOpsService ops) {
        this.ops = ops;
    }

    private static AnalyticsRange window(Integer range, LocalDate from, LocalDate to) {
        try {
            return AnalyticsRange.of(range == null && from == null ? Integer.valueOf(7) : range, from, to);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tarix aralığı yanlışdır: " + e.getMessage());
        }
    }

    @GetMapping("/salons")
    public Map<String, Object> salons(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return ops.salons(window(range, from, to), includeTest);
    }

    @GetMapping("/customers")
    public Map<String, Object> customers(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return ops.customers(window(range, from, to), includeTest);
    }

    @GetMapping("/staff")
    public Map<String, Object> staff(@RequestParam(defaultValue = "false") boolean includeTest) {
        return ops.staff(includeTest);
    }

    /** Without range/from/to: all-time (scope "all"). */
    @GetMapping("/reviews")
    public Map<String, Object> reviews(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        AnalyticsRange w = range == null && from == null && to == null ? null : window(range, from, to);
        return ops.reviews(w, includeTest);
    }

    @GetMapping("/notifications")
    public List<Map<String, Object>> notifications(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return ops.notifications(window(range, from, to), includeTest);
    }
}

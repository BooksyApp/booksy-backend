package com.booksy.growth.funnel;

import java.time.LocalDate;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Weekday x hour visit rhythm for Analitika (FULL admins only: /analytics/** in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsRhythmController {

    private final AnalyticsRhythmService rhythm;

    public AnalyticsRhythmController(AnalyticsRhythmService rhythm) {
        this.rhythm = rhythm;
    }

    @GetMapping("/rhythm")
    public Map<String, Object> rhythm(
            @RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        try {
            // range=1|7|30 (days ending today); with no range and no from the v1 default of 30 days stays.
            if (range != null && from == null) {
                AnalyticsRange r = AnalyticsRange.of(range, null, to);
                return rhythm.rhythm(r.from(), r.to(), includeTest);
            }
            return rhythm.rhythm(from, to, includeTest);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}

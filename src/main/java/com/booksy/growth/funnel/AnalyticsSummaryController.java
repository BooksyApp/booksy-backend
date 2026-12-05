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

/** The Analitika page in one call (FULL admins only, see AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics")
@PreAuthorize("hasRole('ADMIN')")
public class AnalyticsSummaryController {

    private final AnalyticsSummaryService summary;

    public AnalyticsSummaryController(AnalyticsSummaryService summary) {
        this.summary = summary;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary(
            @RequestParam(required = false) Integer range,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        try {
            if (range != null && from == null) {
                AnalyticsRange r = AnalyticsRange.of(range, null, to);
                return summary.summary(r.from(), r.to(), includeTest);
            }
            return summary.summary(from, to, includeTest);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Tarix aralığı yanlışdır: " + e.getMessage());
        }
    }
}

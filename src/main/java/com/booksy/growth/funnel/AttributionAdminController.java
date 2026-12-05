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

/** Which channel brings customers to the site, for the back office (FULL admins only). Counts, no people. */
@RestController
@RequestMapping("/api/admin/attribution")
@PreAuthorize("hasRole('ADMIN')")
public class AttributionAdminController {

    private final AttributionReportService reports;

    public AttributionAdminController(AttributionReportService reports) {
        this.reports = reports;
    }

    @GetMapping("/sources")
    public List<Map<String, Object>> sources(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        try {
            return reports.sources(from, to, includeTest);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}

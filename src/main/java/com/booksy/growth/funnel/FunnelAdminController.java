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

/** Salon acquisition funnel for the back office (FULL admins only, see AdminAccess). Counts, no people. */
@RestController
@RequestMapping("/api/admin/funnel")
@PreAuthorize("hasRole('ADMIN')")
public class FunnelAdminController {

    private final FunnelReportService reports;

    public FunnelAdminController(FunnelReportService reports) {
        this.reports = reports;
    }

    @GetMapping
    public Map<String, Object> funnel(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String app,
            @RequestParam(required = false) String source) {
        try {
            return reports.report(from, to, app, source);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}

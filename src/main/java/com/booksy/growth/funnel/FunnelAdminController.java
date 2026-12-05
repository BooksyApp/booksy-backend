package com.booksy.growth.funnel;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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
    private final FunnelDeviceService devices;
    private final CustomerFunnelReportService customers;

    public FunnelAdminController(FunnelReportService reports, FunnelDeviceService devices,
            CustomerFunnelReportService customers) {
        this.reports = reports;
        this.devices = devices;
        this.customers = customers;
    }

    /** The customer site's funnel: landing, search, salon page, slot, checkout, booking (distinct browsers per step). */
    @GetMapping("/customers")
    public Map<String, Object> customers(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String link,
            @RequestParam(required = false) String campaign,
            @RequestParam(required = false) String platform,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        try {
            return customers.report(from, to, source, link, campaign, platform, includeTest);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping
    public Map<String, Object> funnel(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String app,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) String origin,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        try {
            return reports.report(from, to, app, source, origin, includeTest);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** One row per anonymous device: what it did, in order. Its e-mail only if the device is linked to a user. */
    @GetMapping("/devices")
    public Map<String, Object> devices(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String app,
            @RequestParam(required = false) String origin,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        try {
            return devices.devices(from, to, app, origin, includeTest);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    public record MarkMineRequest(List<String> anonIds) {}

    /** "Mənim cihazımdır": relabel the devices' events as TEST so they leave the real numbers. */
    @PostMapping("/devices/mark-mine")
    public Map<String, Object> markMine(Authentication auth, @RequestBody MarkMineRequest body) {
        try {
            String actor = auth == null || auth.getName() == null ? "unknown" : auth.getName();
            return Map.of("marked", devices.markMine(actor, body == null ? null : body.anonIds()));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }
}

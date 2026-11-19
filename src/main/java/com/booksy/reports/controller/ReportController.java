package com.booksy.reports.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.reports.service.ReportCatalog;
import com.booksy.reports.service.ReportService;
import com.booksy.reports.service.ReportService.Definition;

/**
 * FG-W5-07: the custom report builder. Owner, or a team member with the reports permission
 * (TeamPermissions). The salon is the one in the path, checked by TenantAuthorizationFilter, and is
 * the first bind parameter of every statement.
 *
 * GET    /api/businesses/{businessId}/custom-reports/catalog   datasets, columns, groupings, filters
 * POST   /api/businesses/{businessId}/custom-reports/run       run a definition
 * GET    /api/businesses/{businessId}/custom-reports           saved reports
 * POST   /api/businesses/{businessId}/custom-reports           save one {name, definition}
 * DELETE /api/businesses/{businessId}/custom-reports/{id}
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/custom-reports")
public class ReportController {

    private final ReportService reports;

    public ReportController(ReportService reports) {
        this.reports = reports;
    }

    public record SaveRequest(String name, Definition definition) {}

    @GetMapping("/catalog")
    public List<Map<String, Object>> catalog(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return ReportCatalog.describe();
    }

    @PostMapping("/run")
    public Map<String, Object> run(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody Definition body) {
        return reports.run(businessId, body);
    }

    @GetMapping
    public List<Map<String, Object>> saved(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return reports.listSaved(businessId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> save(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody SaveRequest body, HttpServletRequest request) {
        Long userId = null;
        try {
            String h = request.getHeader("X-User-Id");
            if (h != null && !h.isBlank()) userId = Long.parseLong(h.trim());
        } catch (NumberFormatException ignored) { /* stays null */ }
        return reports.save(businessId, body.name(), body.definition(), userId);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId, @PathVariable UUID id) {
        reports.delete(businessId, id);
    }
}

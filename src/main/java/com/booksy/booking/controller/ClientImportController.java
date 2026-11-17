package com.booksy.booking.controller;

import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.ClientImport;
import com.booksy.platform.audit.AuditLogService;

/**
 * FG-W1-02: client import. The hub parses the CSV/XLSX file and maps its columns; these two
 * calls classify the rows (preview, nothing written) and apply them. Who may: CLIENTS_MANAGE
 * (TeamPermissions: writes under /api/clients). Every import is in the audit log.
 */
@RestController
public class ClientImportController {

    public record ImportRequest(List<ClientImport.Row> rows) {}

    private final ClientImport imports;
    private final AuditLogService audit;

    public ClientImportController(ClientImport imports, AuditLogService audit) {
        this.imports = imports;
        this.audit = audit;
    }

    @PostMapping("/api/clients/business/{businessId}/import/preview")
    public ClientImport.Plan preview(@PathVariable long businessId, @RequestBody ImportRequest body) {
        return imports.plan(businessId, body == null ? null : body.rows());
    }

    @PostMapping("/api/clients/business/{businessId}/import")
    public ClientImport.Plan run(@PathVariable long businessId, @RequestBody ImportRequest body, HttpServletRequest req) {
        ClientImport.Plan plan = imports.run(businessId, body == null ? null : body.rows());
        audit.record(businessId, userId(req), "POST", "clients", null, req.getRequestURI(), 200,
                "IMPORT clients: " + plan.counts());
        return plan;
    }

    private static Long userId(HttpServletRequest req) {
        String s = req.getHeader("X-User-Id");
        try {
            return s == null || s.isBlank() ? null : Long.valueOf(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

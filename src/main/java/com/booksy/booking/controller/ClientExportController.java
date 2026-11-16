package com.booksy.booking.controller;

import java.time.LocalDate;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.ClientCsvExport;
import com.booksy.platform.audit.AuditLogService;

/**
 * GET /api/clients/business/{businessId}/export — the salon's client list as CSV (R02, G3).
 *
 * Who may: the owner, or a team role with "Run marketing" (the Manager role has it, the
 * default Staff role does not) — enforced in TeamPermissions. Every export is written to the
 * audit log with who took it and how many rows: a whole client list leaving the system is
 * exactly the event an owner must be able to look up afterwards.
 */
@RestController
public class ClientExportController {

    private final ClientCsvExport export;
    private final AuditLogService audit;

    public ClientExportController(ClientCsvExport export, AuditLogService audit) {
        this.export = export;
        this.audit = audit;
    }

    @GetMapping("/api/clients/business/{businessId}/export")
    public ResponseEntity<byte[]> exportClients(@PathVariable long businessId, HttpServletRequest req) {
        ClientCsvExport.Csv csv = export.export(businessId);
        audit.record(businessId, userId(req), "GET", "clients", null, req.getRequestURI(), 200,
                "EXPORT client list CSV (" + csv.rows() + " clients)");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"clients-" + businessId + "-" + LocalDate.now() + ".csv\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8))
                .body(csv.body());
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

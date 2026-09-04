package com.booksy.booking.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

/**
 * Lightweight client endpoints backed by the appointments table.
 *
 * GET  /api/clients/business/{businessId}    list clients for a business
 * GET  /api/clients/{id}                     get a client by id (returns from appointment data)
 * POST /api/clients/business/{businessId}    create/register a new client record
 *
 * Clients without a registered account are identified by their name/phone/email
 * from appointment records.
 */
@RestController
@Slf4j
@RequestMapping("/api/clients")
public class ClientController {

    private final JdbcTemplate jdbc;
    private final com.booksy.booking.service.BusinessClientDirectory businessClients;  // #153
    private final com.booksy.platform.web.IdempotencyGuard idempotency;               // #160

    public ClientController(JdbcTemplate jdbc, com.booksy.booking.service.BusinessClientDirectory businessClients,
                            com.booksy.platform.web.IdempotencyGuard idempotency) {
        this.jdbc = jdbc;
        this.businessClients = businessClients;
        this.idempotency = idempotency;
    }

    // ── GET /api/clients/business/{businessId} ────────────────────────────

    /** #153: one shared implementation with GET /api/bookings/business/{id}/clients. */
    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> getClientsByBusiness(@PathVariable int businessId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return businessClients.listForBusiness(businessId, com.booksy.platform.web.PageBounds.of(limit, offset));  // #157
    }

    // ── GET /api/clients/{id} ─────────────────────────────────────────────

    @GetMapping("/{id}")
    public Map<String, Object> getClientById(@PathVariable long id) {
        // Try clients table first
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT * FROM clients WHERE id = ?", id);
            if (!rows.isEmpty()) return toClientDtoFromTable(rows.get(0));
        } catch (Exception ignored) { /* clients table may not exist */ }

        // Fall back: look up by client_id in appointments
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT client_id AS id, client_name, client_phone, client_email, business_id, " +
                "COUNT(*) AS total_visits, SUM(price) AS total_spent, MAX(appointment_date) AS last_visit_date " +
                "FROM appointments WHERE client_id = ? GROUP BY client_id, client_name, client_phone, client_email, business_id LIMIT 1",
                id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        return businessClients.toDto(rows.get(0), 0);   // #153: shared mapping
    }

    // ── POST /api/clients/business/{businessId} ───────────────────────────

    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createClient(
            @PathVariable int businessId,
            @RequestBody Map<String, Object> body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey) {

        // #160: replay a create with the same Idempotency-Key.
        var replay = idempotency.lookup("client", idemKey);
        if (replay.isPresent()) return getClientById(replay.get());

        String firstName = (String) body.getOrDefault("firstName", "");
        String lastName = (String) body.get("lastName");
        String email = (String) body.get("email");
        String phone = (String) body.get("phone");
        if (firstName.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "firstName is required");

        String fullName = firstName.trim() + (lastName != null && !lastName.isBlank() ? " " + lastName.trim() : "");

        // Try inserting into clients table
        try {
            Long clientId = jdbc.queryForObject(
                    "INSERT INTO clients (business_id, first_name, last_name, email, phone, status, created_at, updated_at) " +
                    "VALUES (?,?,?,?,?,'ACTIVE',?,?) RETURNING id",
                    Long.class,
                    businessId, firstName.trim(), lastName,
                    email, phone,
                    Timestamp.valueOf(LocalDateTime.now()), Timestamp.valueOf(LocalDateTime.now()));
            if (clientId == null) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create client");
            idempotency.record("client", idemKey, clientId);   // #160
            List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM clients WHERE id = ?", clientId);
            return rows.isEmpty() ? buildMinimalClient(clientId, businessId, firstName, lastName, email, phone) : toClientDtoFromTable(rows.get(0));
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A client with these details already exists");
        } catch (Exception e) {
            // The clients table is Flyway-managed (V2__sales_and_clients), so a failure
            // here is a real DB error. Surface it instead of returning a fabricated
            // client with a random id — which would make the UI believe a client was
            // saved when it was not, breaking every later reference to that id.
            log.error("Failed to create client for business {}", businessId, e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create client");
        }
    }

    // ── helpers ───────────────────────────────────────────────────────────
    // #153: the appointment-derived client DTO now lives in BusinessClientDirectory.toDto

    private Map<String, Object> toClientDtoFromTable(Map<String, Object> row) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", row.get("id"));
        dto.put("businessId", row.get("business_id"));
        dto.put("firstName", row.get("first_name"));
        dto.put("lastName", row.get("last_name"));
        dto.put("email", row.get("email"));
        dto.put("phone", row.get("phone"));
        dto.put("birthday", row.get("birthday"));
        dto.put("gender", row.get("gender"));
        dto.put("address", row.get("address"));
        dto.put("city", row.get("city"));
        dto.put("state", row.get("state"));
        dto.put("zipCode", row.get("zip_code"));
        dto.put("country", row.get("country"));
        dto.put("notes", row.get("notes"));
        dto.put("avatarUrl", row.get("avatar_url"));
        dto.put("preferredLanguage", row.get("preferred_language"));
        dto.put("preferredContactMethod", row.get("preferred_contact_method"));
        dto.put("status", row.getOrDefault("status", "ACTIVE"));
        dto.put("allowMarketingEmails", row.get("allow_marketing_emails"));
        dto.put("allowSmsNotifications", row.get("allow_sms_notifications"));
        Object createdAt = row.get("created_at");
        dto.put("createdAt", createdAt != null ? createdAt.toString() : null);
        Object updatedAt = row.get("updated_at");
        dto.put("updatedAt", updatedAt != null ? updatedAt.toString() : null);
        dto.put("totalVisits", 0);
        dto.put("totalSpent", null);
        dto.put("lastVisitDate", null);
        dto.put("pendingAppointments", 0);
        dto.put("confirmedAppointments", 0);
        dto.put("completedAppointments", 0);
        dto.put("cancelledAppointments", 0);
        return dto;
    }

    private Map<String, Object> buildMinimalClient(Long id, int businessId, String firstName, String lastName, String email, String phone) {
        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", id);
        dto.put("businessId", businessId);
        dto.put("firstName", firstName);
        dto.put("lastName", lastName);
        dto.put("email", email);
        dto.put("phone", phone);
        dto.put("birthday", null);
        dto.put("gender", null);
        dto.put("address", null);
        dto.put("city", null);
        dto.put("state", null);
        dto.put("zipCode", null);
        dto.put("country", null);
        dto.put("notes", null);
        dto.put("avatarUrl", null);
        dto.put("preferredLanguage", null);
        dto.put("preferredContactMethod", null);
        dto.put("status", "ACTIVE");
        dto.put("allowMarketingEmails", null);
        dto.put("allowSmsNotifications", null);
        dto.put("createdAt", LocalDateTime.now().toString());
        dto.put("updatedAt", LocalDateTime.now().toString());
        dto.put("totalVisits", 0);
        dto.put("totalSpent", null);
        dto.put("lastVisitDate", null);
        dto.put("pendingAppointments", 0);
        dto.put("confirmedAppointments", 0);
        dto.put("completedAppointments", 0);
        dto.put("cancelledAppointments", 0);
        return dto;
    }
}

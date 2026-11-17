package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.dto.ClientCreateRequest;
import com.booksy.booking.dto.ClientUpdateRequest;
import com.booksy.booking.service.ClientService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Thin HTTP layer for the lightweight client endpoints backed by the appointments
 * / clients tables. Logic lives in {@link ClientService} (#72).
 *
 * GET    /api/clients/business/{businessId}   list clients for a business
 * GET    /api/clients/{id}                    get a client by id
 * POST   /api/clients/business/{businessId}   create a client record
 * PUT    /api/clients/{id}                    update a client (#298)
 * DELETE /api/clients/{id}                    soft-delete a client (#298)
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.CLIENT)
@RestController
@RequestMapping("/api/clients")
public class ClientController {

    private final ClientService clients;

    public ClientController(ClientService clients) {
        this.clients = clients;
    }

    /** #153: one shared implementation with GET /api/bookings/business/{id}/clients. */
    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> getClientsByBusiness(@PathVariable int businessId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return clients.listForBusiness(businessId, limit, offset);
    }

    @GetMapping("/{id}")
    public Map<String, Object> getClientById(@PathVariable @IdOf(PublicIdKind.CLIENT) long id) {
        return clients.getById(id);
    }

    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createClient(
            @PathVariable int businessId,
            @jakarta.validation.Valid @RequestBody ClientCreateRequest body,
            @RequestHeader(value = "Idempotency-Key", required = false) String idemKey) {
        return clients.create(businessId, body, idemKey);
    }

    @PutMapping("/{id}")
    public Map<String, Object> updateClient(@PathVariable @IdOf(PublicIdKind.CLIENT) long id,
            @jakarta.validation.Valid @RequestBody ClientUpdateRequest body) {
        return clients.update(id, body);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteClient(@PathVariable @IdOf(PublicIdKind.CLIENT) long id) {
        clients.deactivate(id);
    }

    /** GET /api/clients/{id}/export — GDPR data export (#296). */
    @GetMapping("/{id}/export")
    @com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.CLIENT, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "profile", kind = com.booksy.platform.ids.api.PublicIdKind.CLIENT), @com.booksy.platform.ids.api.IdsOut.Nest(key = "appointments", kind = com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)})
    public Map<String, Object> exportClient(@PathVariable @IdOf(PublicIdKind.CLIENT) long id) {
        return clients.export(id);
    }

    /** DELETE /api/clients/{id}/personal-data — GDPR erasure: anonymise, keep financial rows (#296). */
    @DeleteMapping("/{id}/personal-data")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void eraseClient(@PathVariable @IdOf(PublicIdKind.CLIENT) long id) {
        clients.erasePersonalData(id);
    }
}

package com.booksy.integration.controller;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.api.ExternalBookingApi;
import com.booksy.integration.service.ApiScopes;
import com.booksy.integration.service.ExtReadService;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.platform.security.ApiKeyAuthFilter;
import com.booksy.platform.security.ApiKeyPrincipal;

/**
 * FG-W5-11: the open API, v1. Called with {@code Authorization: Bearer <key>}; ApiKeyAuthFilter has
 * already checked the key, rate-limited it and left its principal on the request. The salon is the
 * key's salon: no path or body field names a salon, so there is nothing to tamper with.
 *
 * GET  /api/v1/ext/services    read:services
 * GET  /api/v1/ext/staff       read:services
 * GET  /api/v1/ext/bookings    read:bookings   ?from&to&status&limit&offset
 * POST /api/v1/ext/bookings    write:bookings
 * GET  /api/v1/ext/clients     read:clients
 */
@RestController
@RequestMapping("/api/v1/ext")
public class ExtApiController {

    private final ExtReadService reads;
    private final ExternalBookingApi bookings;
    private final PublicIds publicIds;

    public ExtApiController(ExtReadService reads, ExternalBookingApi bookings, PublicIds publicIds) {
        this.reads = reads;
        this.bookings = bookings;
        this.publicIds = publicIds;
    }

    public record CreateBookingRequest(
            @NotNull UUID serviceId,
            @NotNull UUID staffId,
            @NotNull LocalDate date,
            @NotNull LocalTime startTime,
            @NotBlank @Size(max = 255) String clientName,
            @Size(max = 50) String clientPhone,
            @Size(max = 255) String clientEmail,
            @Size(max = 2000) String notes,
            @Size(max = 100) String idempotencyKey) {}

    private static ApiKeyPrincipal principal(HttpServletRequest request, String scope) {
        Object p = request.getAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR);
        if (!(p instanceof ApiKeyPrincipal key)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "A valid API key is required");
        }
        if (!key.has(scope)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This key does not have the " + scope + " scope");
        }
        return key;
    }

    @GetMapping("/services")
    public List<Map<String, Object>> services(HttpServletRequest request,
            @RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset) {
        return reads.services(principal(request, ApiScopes.READ_SERVICES).businessId(), limit, offset);
    }

    @GetMapping("/staff")
    public List<Map<String, Object>> staff(HttpServletRequest request,
            @RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset) {
        return reads.staff(principal(request, ApiScopes.READ_SERVICES).businessId(), limit, offset);
    }

    @GetMapping("/bookings")
    public List<Map<String, Object>> bookings(HttpServletRequest request,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset) {
        return reads.bookings(principal(request, ApiScopes.READ_BOOKINGS).businessId(), from, to, status, limit, offset);
    }

    @PostMapping("/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createBooking(HttpServletRequest request, @Valid @RequestBody CreateBookingRequest body) {
        ApiKeyPrincipal key = principal(request, ApiScopes.WRITE_BOOKINGS);
        long businessId = key.businessId();
        // The ids are looked up inside the key's salon: another salon's service or staff is "not found".
        long serviceId = resolve(PublicIdKind.SERVICE, body.serviceId(), businessId, "service");
        long staffId = resolve(PublicIdKind.STAFF, body.staffId(), businessId, "staff member");
        String idem = body.idempotencyKey() == null || body.idempotencyKey().isBlank() ? null
                : "ext:" + key.keyId() + ":" + body.idempotencyKey().trim();
        UUID id = bookings.create(new ExternalBookingApi.NewBooking(businessId, serviceId, staffId, body.date(),
                body.startTime(), body.clientName(), body.clientPhone(), body.clientEmail(), body.notes(), idem));
        return reads.booking(businessId, id);
    }

    @GetMapping("/clients")
    public List<Map<String, Object>> clients(HttpServletRequest request,
            @RequestParam(required = false) Integer limit, @RequestParam(required = false) Integer offset) {
        return reads.clients(principal(request, ApiScopes.READ_CLIENTS).businessId(), limit, offset);
    }

    private long resolve(PublicIdKind kind, UUID id, long businessId, String what) {
        try {
            return publicIds.resolve(kind, id, businessId);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown " + what);
        }
    }
}

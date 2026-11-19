package com.booksy.integration.controller;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.integration.service.ExtFeedService;
import com.booksy.platform.security.ApiKeyAuthFilter;
import com.booksy.platform.security.ApiKeyPrincipal;
import com.booksy.platform.settings.IntegrationSwitches;

/**
 * Read-only feeds for Power BI and Google Sheets, on the open API's key:
 * {@code GET /api/v1/ext/feed/{bookings|clients|sales|staff|services}[.csv|.json]}
 * with {@code from}, {@code to}, {@code updated_since} (ISO instant), {@code cursor}, {@code limit}.
 * JSON answers {@code {data, next}}; CSV puts the next cursor in {@code X-Next-Cursor}. The key may come in
 * {@code Authorization: Bearer} or, because IMPORTDATA cannot send headers, in {@code ?api_key=} (feeds only).
 */
@RestController
@RequestMapping("/api/v1/ext/feed")
public class ExtFeedController {

    private static final MediaType CSV = MediaType.parseMediaType("text/csv;charset=UTF-8");

    private final ExtFeedService feeds;
    private final IntegrationSwitches switches;

    public ExtFeedController(ExtFeedService feeds, IntegrationSwitches switches) {
        this.feeds = feeds;
        this.switches = switches;
    }

    @GetMapping("/{name}")
    public ResponseEntity<?> feed(HttpServletRequest request, @PathVariable String name,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(name = "updated_since", required = false) String updatedSince,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String format) {
        Object p = request.getAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR);
        if (!(p instanceof ApiKeyPrincipal key)) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "A valid API key is required");
        }
        if (!switches.enabled("data_feeds")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Data feeds are switched off by booqi for now");
        }
        String entity = name;
        String fmt = format;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            entity = name.substring(0, dot);
            fmt = name.substring(dot + 1);
        }
        ExtFeedService.Entity e = ExtFeedService.ENTITIES.get(entity);
        if (e == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown feed");
        if (!key.has(e.scope())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This key does not have the " + e.scope() + " scope");
        }
        boolean csv = "csv".equalsIgnoreCase(fmt);
        if (fmt != null && !csv && !"json".equalsIgnoreCase(fmt)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Format is csv or json");
        }
        OffsetDateTime since = null;
        if (updatedSince != null && !updatedSince.isBlank()) {
            try {
                since = OffsetDateTime.parse(updatedSince.trim());
            } catch (DateTimeParseException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "updated_since is an ISO instant like 2026-11-01T00:00:00Z");
            }
        }
        // The salon is the key's own; nothing in the request names one.
        ExtFeedService.Page page = feeds.page(key.businessId(), entity, from, to, since, cursor, limit);
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (page.next() != null) ok.header("X-Next-Cursor", page.next());
        if (csv) {
            return ok.header(HttpHeaders.CONTENT_TYPE, CSV.toString())
                    .body(ExtFeedService.csv(page.rows(), ExtFeedService.header(entity)));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("data", page.rows());
        body.put("next", page.next());
        return ok.contentType(MediaType.APPLICATION_JSON).body(body);
    }
}

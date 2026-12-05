package com.booksy.growth.pipeline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/** Salon pipeline board (back office). FULL admins only, see AdminAccess; every write is audited. */
@RestController
@RequestMapping("/api/admin/pipeline")
@PreAuthorize("hasRole('ADMIN')")
public class PipelineAdminController {

    private static final int MAX_CSV_BYTES = 2_000_000;

    private final PipelineService service;

    public PipelineAdminController(PipelineService service) {
        this.service = service;
    }

    public record EventRequest(String kind, String text) {}

    public record ImportRequest(String csv) {}

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(required = false) String stage, @RequestParam(required = false) String q,
                                          @RequestParam(required = false, defaultValue = "false") boolean due) {
        return service.list(stage, q, due);
    }

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        return service.summary();
    }

    @GetMapping("/queue")
    public Map<String, Object> queue(@RequestParam(required = false, defaultValue = "10") int limit) {
        return service.queue(limit);
    }

    @GetMapping("/insights")
    public Map<String, Object> insights() {
        return service.insights();
    }

    @PostMapping("/bulk")
    public Map<String, Object> bulk(Authentication auth, @RequestBody Map<String, Object> body) {
        return service.bulk(body, actor(auth));
    }

    @PostMapping("/{id}/sent")
    public Map<String, Object> sent(Authentication auth, @PathVariable UUID id, @RequestBody(required = false) Map<String, Object> body) {
        return service.sent(id, body, actor(auth));
    }

    @PostMapping("/{id}/snooze")
    public Map<String, Object> snooze(Authentication auth, @PathVariable UUID id, @RequestBody(required = false) Map<String, Object> body) {
        return service.snooze(id, body, actor(auth));
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id) {
        return service.get(id);
    }

    @ResponseStatus(HttpStatus.CREATED)
    @PostMapping
    public Map<String, Object> create(Authentication auth, @RequestBody Map<String, Object> body) {
        return service.create(body, actor(auth));
    }

    @PatchMapping("/{id}")
    public Map<String, Object> patch(Authentication auth, @PathVariable UUID id, @RequestBody Map<String, Object> body) {
        return service.patch(id, body, actor(auth));
    }

    @PostMapping("/{id}/events")
    public Map<String, Object> event(Authentication auth, @PathVariable UUID id, @RequestBody EventRequest body) {
        return service.addEvent(id, body.kind(), body.text(), actor(auth));
    }

    @PostMapping("/{id}/convert")
    public Map<String, Object> convert(Authentication auth, HttpServletRequest http, @PathVariable UUID id,
                                       @RequestBody(required = false) Map<String, Object> body) {
        return service.convert(id, body, actor(auth), actorId(http));
    }

    @PostMapping(value = "/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> importJson(Authentication auth, @RequestBody ImportRequest body) {
        if (body == null || body.csv() == null || body.csv().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "CSV mətni boşdur");
        if (body.csv().length() > MAX_CSV_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "CSV çox böyükdür");
        return service.importCsv(body.csv(), actor(auth));
    }

    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> importFile(Authentication auth, @RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Fayl boşdur");
        if (file.getSize() > MAX_CSV_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "CSV çox böyükdür");
        return service.importCsv(new String(file.getBytes(), StandardCharsets.UTF_8), actor(auth));
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }

    private static Long actorId(HttpServletRequest http) {
        try {
            String h = http.getHeader("X-User-Id");
            return h == null || h.isBlank() ? null : Long.valueOf(h.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

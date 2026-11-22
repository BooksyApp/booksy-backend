package com.booksy.platform.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * POST /api/uploads (signed in, multipart "file" + "purpose") → {id, url, width, height}.
 * GET  /api/public/uploads/{uuid}.jpg serves it to anyone: these are photos meant for public
 * pages, addressed by an unguessable random id.
 */
@RestController
public class UploadController {

    private final ImageStorage storage;
    private final JdbcTemplate jdbc;
    private final PrivateUploads privateUploads;

    public UploadController(ImageStorage storage, JdbcTemplate jdbc, PrivateUploads privateUploads) {
        this.storage = storage;
        this.jdbc = jdbc;
        this.privateUploads = privateUploads;
    }

    @PostMapping(value = "/api/uploads", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> upload(@RequestParam("file") MultipartFile file,
                                                      @RequestParam("purpose") String purpose,
                                                      Authentication auth) throws IOException {
        if (auth == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        ImageStorage.Purpose p;
        try {
            p = ImageStorage.Purpose.valueOf(purpose.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown purpose " + purpose);
        }
        Long userId = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth.getName());
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        ImageStorage.Stored s = storage.store(userId, p, file.getBytes());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of(
                "id", s.id(), "url", s.url(), "width", s.width(), "height", s.height()));
    }

    @GetMapping("/api/public/uploads/{name}")
    public ResponseEntity<Resource> serve(@PathVariable String name,
            @RequestParam(value = "exp", required = false) Long exp,
            @RequestParam(value = "sig", required = false) String sig,
            @RequestParam(value = "w", required = false) Integer w) throws IOException {
        // W1-09: a client photo needs the short-lived signature only the salon's own API hands out.
        if (storage.isPrivate(name)) {
            if (!privateUploads.valid(name, exp, sig)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            Path file = storage.fileFor(name).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            return ResponseEntity.ok()
                    .contentType(MediaType.IMAGE_JPEG)
                    .contentLength(Files.size(file))
                    .cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePrivate())
                    .header("X-Content-Type-Options", "nosniff")
                    .header("Referrer-Policy", "no-referrer")
                    .body(new FileSystemResource(file));
        }
        Path file = (w == null ? storage.fileFor(name) : storage.variantFor(name, w))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_JPEG)
                .contentLength(Files.size(file))
                // The name is a random id that never points at different bytes: cache for good.
                .cacheControl(CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable())
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(file));
    }
}

package com.booksy.looks.controller;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.looks.service.StoriesService;
import com.booksy.moderation.api.CustomerBlocksApi;

/** Stories v2 (see StoriesService). Salon routes sit under /api/businesses/{id} so the tenant filter checks the salon. */
@RestController
public class StoriesController {

    private final StoriesService stories;
    private final JdbcTemplate jdbc;
    private final CustomerBlocksApi blocks;

    public StoriesController(StoriesService stories, JdbcTemplate jdbc, CustomerBlocksApi blocks) {
        this.stories = stories;
        this.jdbc = jdbc;
        this.blocks = blocks;
    }

    @GetMapping("/api/businesses/{businessId}/stories")
    public List<Map<String, Object>> own(@PathVariable long businessId) {
        return stories.listOwn(businessId);
    }

    public record AddStory(String upload, String caption, String photoTags) {}

    /** A photo already uploaded with purpose LOOK: {upload, caption?}. */
    @PostMapping(value = "/api/businesses/{businessId}/stories", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addPhoto(@PathVariable long businessId, @RequestBody AddStory body, Authentication auth) {
        if (body == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing body");
        return stories.createPhoto(businessId, userId(auth), body.upload(), body.caption(), body.photoTags());
    }

    /** A photo (JPEG/PNG) or short video (MP4/WebM, up to 25 MB) sent directly: multipart {file, caption?}. */
    @PostMapping(value = "/api/businesses/{businessId}/stories", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> addFile(@PathVariable long businessId, @RequestParam("file") MultipartFile file,
            @RequestParam(value = "caption", required = false) String caption,
            @RequestParam(value = "photoTags", required = false) String photoTags, Authentication auth) throws IOException {
        return stories.createFromBytes(businessId, userId(auth), file.getBytes(), caption, photoTags);
    }

    @DeleteMapping("/api/businesses/{businessId}/stories/{storyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable long businessId, @PathVariable UUID storyId) {
        stories.delete(businessId, storyId);
    }

    /** Public rings: salons with active stories and their items, newest ring first (seen is always false here). */
    @GetMapping("/api/public/salons/stories")
    public List<Map<String, Object>> publicRings(@RequestParam(required = false) Integer limit, Authentication auth) {
        return stories.rings(null, limit, blocks.forPrincipal(auth == null ? null : auth.getName()).salons());
    }

    /** Same rings for the signed-in customer: real seen state, unseen rings first. */
    @GetMapping("/api/customer/stories/v2")
    public List<Map<String, Object>> customerRings(Authentication auth, @RequestParam(required = false) Integer limit) {
        long uid = userId(auth);
        return stories.rings(uid, limit, blocks.forUser(uid).salons());
    }

    @PostMapping("/api/customer/stories/v2/{storyId}/seen")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void seen(Authentication auth, @PathVariable UUID storyId) {
        stories.markSeen(userId(auth), storyId);
    }

    @GetMapping("/api/public/salons/story-media/{name}")
    public ResponseEntity<Resource> media(@PathVariable String name) throws IOException {
        Path f = stories.videoFile(name).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return ResponseEntity.ok()
                .contentType(name.endsWith(".webm") ? MediaType.parseMediaType("video/webm") : MediaType.parseMediaType("video/mp4"))
                .contentLength(Files.size(f))
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .header("X-Content-Type-Options", "nosniff")
                .body(new FileSystemResource(f));
    }

    private long userId(Authentication auth) {
        Long id = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth == null ? "" : auth.getName());
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return id;
    }
}

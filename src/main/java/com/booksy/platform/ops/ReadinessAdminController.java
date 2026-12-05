package com.booksy.platform.ops;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Salon readiness + release/link health for the back office (FULL admins only). */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
public class ReadinessAdminController {

    private final SalonReadinessService readiness;
    private final ReleasesService releases;

    public ReadinessAdminController(SalonReadinessService readiness, ReleasesService releases) {
        this.readiness = readiness;
        this.releases = releases;
    }

    @GetMapping("/businesses/{id}/readiness")
    public Map<String, Object> one(@PathVariable long id) {
        return readiness.one(id);
    }

    @GetMapping("/businesses/readiness")
    public List<Map<String, Object>> batch(@RequestParam("ids") String ids) {
        List<Long> parsed = new ArrayList<>();
        for (String p : ids.split(",")) {
            if (p.isBlank()) continue;
            try {
                parsed.add(Long.parseLong(p.trim()));
            } catch (NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids must be comma-separated numbers");
            }
        }
        return readiness.many(parsed);
    }

    @GetMapping("/releases")
    public Map<String, Object> releases() {
        return releases.snapshot();
    }
}

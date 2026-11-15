package com.booksy.platform.admin;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** One-off platform maintenance jobs. ADMIN only (here and in SecurityConfig for /api/admin/**). */
@RestController
@RequestMapping("/api/admin/maintenance")
@PreAuthorize("hasRole('ADMIN')")
public class PlatformMaintenanceController {

    private final ExternalImageMigration images;

    public PlatformMaintenanceController(ExternalImageMigration images) {
        this.images = images;
    }

    /** SEC-25: move salon images that are still external links into our uploads. Dry run by default. */
    @PostMapping("/external-images")
    public Map<String, Object> migrateExternalImages(Authentication auth,
            @RequestParam(defaultValue = "true") boolean dryRun) {
        return images.run(auth == null ? "system" : auth.getName(), dryRun);
    }
}

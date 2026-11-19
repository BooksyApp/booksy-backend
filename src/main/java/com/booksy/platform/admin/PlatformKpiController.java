package com.booksy.platform.admin;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only page counters for the back office; every admin level may read them (GET). */
@RestController
@RequestMapping("/api/admin/kpis")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class PlatformKpiController {

    private final PlatformKpiService kpis;

    @GetMapping
    public Map<String, Object> all() {
        return kpis.all();
    }
}

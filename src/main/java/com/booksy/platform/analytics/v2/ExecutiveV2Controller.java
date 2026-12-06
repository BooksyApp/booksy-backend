package com.booksy.platform.analytics.v2;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Analytics v2, EXECUTIVE page. FULL admins only ({@code /analytics/**} in AdminAccess). */
@RestController
@RequestMapping("/api/admin/analytics/v2")
@PreAuthorize("hasRole('ADMIN')")
public class ExecutiveV2Controller {

    private final ExecutiveService executive;

    public ExecutiveV2Controller(ExecutiveService executive) {
        this.executive = executive;
    }

    @GetMapping("/definitions")
    public Map<String, Object> definitions() {
        return Map.of("timezone", "Asia/Baku", "definition", "All analytics terms, defined once.", "data", AnalyticsDefinitions.asData());
    }

    @GetMapping("/executive/north-star")
    public Map<String, Object> northStar(V2Query q) {
        return executive.northStar(q.window(84));
    }

    @GetMapping("/executive/targets")
    public Map<String, Object> targets(V2Query q) {
        return executive.targets(q.window());
    }

    @GetMapping("/executive/wow")
    public Map<String, Object> wow(V2Query q) {
        return executive.wow(q.window(7));
    }

    @GetMapping("/executive/summary")
    public Map<String, Object> summary(V2Query q) {
        return executive.summary(q.window(7));
    }

    @GetMapping("/executive/trend")
    public Map<String, Object> trend(V2Query q, @RequestParam(required = false) String metric) {
        try {
            return executive.trend(metric, q.window());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @GetMapping("/executive/concentration")
    public Map<String, Object> concentration(V2Query q) {
        return executive.concentration(q.window());
    }
}

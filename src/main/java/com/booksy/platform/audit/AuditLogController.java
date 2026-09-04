package com.booksy.platform.audit;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * #297: GET /api/businesses/{businessId}/audit-log — tenant-scoped by the existing
 * {@code /api/businesses:@self} tenant mapping (the caller must own {businessId}).
 */
@RestController
@RequiredArgsConstructor
public class AuditLogController {

    private final AuditLogService audit;

    @GetMapping("/api/businesses/{businessId}/audit-log")
    public List<Map<String, Object>> forBusiness(
            @PathVariable long businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(defaultValue = "100") int limit,
            @RequestParam(defaultValue = "0") int offset) {
        return audit.forBusiness(businessId, from, to, limit, offset);
    }
}

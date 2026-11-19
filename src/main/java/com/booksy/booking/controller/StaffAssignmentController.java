package com.booksy.booking.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The salon's own order for PRIORITY assignment ("any master" goes to the first free master in this
 * order). Tenant-scoped by the /api filter through the business id in the path.
 */
@com.booksy.platform.ids.api.IdsOut(PublicIdKind.STAFF)
@RestController
@RequestMapping("/api/staff-assignment/business/{businessId}")
@RequiredArgsConstructor
public class StaffAssignmentController {

    private final JdbcTemplate jdbc;

    /** Active masters, in the priority order (those never ordered come last, by name). */
    @GetMapping
    public List<Map<String, Object>> order(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long businessId) {
        return jdbc.query("SELECT id, name, assignment_priority FROM staff WHERE business_id = ? AND is_active = true "
                + "ORDER BY assignment_priority NULLS LAST, name, id", (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getLong("id"));
            m.put("name", rs.getString("name"));
            m.put("priority", rs.getObject("assignment_priority"));
            return m;
        }, businessId);
    }

    public record OrderRequest(@IdOf(PublicIdKind.STAFF) List<Long> staffIds) {}

    /** The first id gets priority 1, and so on. Every id must be a master of this salon. */
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long businessId, @RequestBody OrderRequest body) {
        List<Long> ids = body.staffIds() == null ? new ArrayList<>() : body.staffIds();
        for (Long id : ids) {
            Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ? AND business_id = ?",
                    Integer.class, id, businessId);
            if (own == null || own == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown staff member");
        }
        for (int i = 0; i < ids.size(); i++) {
            jdbc.update("UPDATE staff SET assignment_priority = ? WHERE id = ? AND business_id = ?", i + 1, ids.get(i), businessId);
        }
    }
}

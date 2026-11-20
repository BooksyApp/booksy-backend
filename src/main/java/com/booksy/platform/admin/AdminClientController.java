package com.booksy.platform.admin;

import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.audit.AuditLogService;

/**
 * Salon client records (name, phone, email, birthday) are customer data: a salon cannot edit
 * or merge them, only booqi platform admins can. A business token gets 403 here twice over —
 * SecurityConfig gates /api/admin/** and the class carries the role check.
 */
@RestController
@RequestMapping("/api/admin/clients")
@PreAuthorize("hasRole('ADMIN')")
public class AdminClientController {

    private final JdbcTemplate jdbc;
    private final AuditLogService audit;

    public AdminClientController(JdbcTemplate jdbc, AuditLogService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    private static final String SELECT = "SELECT c.id, c.business_id AS \"businessId\", b.name AS \"businessName\", c.first_name AS \"firstName\", "
            + "c.last_name AS \"lastName\", c.email, c.phone, CAST(c.birthday AS text) AS birthday, c.notes, "
            + "(SELECT COUNT(*) FROM appointments a WHERE a.client_id = c.id) AS appointments "
            + "FROM clients c LEFT JOIN businesses b ON b.id = c.business_id ";

    /** Search by name, phone or email across every salon (newest first, capped). */
    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(required = false) String q, @RequestParam(defaultValue = "50") int limit) {
        int cap = Math.max(1, Math.min(limit, 200));
        String term = q == null ? "" : q.trim();
        if (term.isEmpty()) return jdbc.queryForList(SELECT + "ORDER BY c.id DESC LIMIT ?", cap);
        String like = "%" + term.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        String digits = term.replaceAll("[^0-9]", "");
        String phoneLike = "%" + (digits.isEmpty() ? "x" : digits) + "%";
        return jdbc.queryForList(SELECT + "WHERE LOWER(COALESCE(c.first_name, '') || ' ' || COALESCE(c.last_name, '')) LIKE ? "
                + "OR LOWER(COALESCE(c.email, '')) LIKE ? OR regexp_replace(COALESCE(c.phone, ''), '[^0-9]', '', 'g') LIKE ? "
                + "ORDER BY c.id DESC LIMIT ?", like, like, phoneLike, cap);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable long id) {
        requireClient(id);
        return jdbc.queryForMap(SELECT + "WHERE c.id = ?", id);
    }

    /** What a merge would move: row counts per table for the duplicate, before anything is changed. */
    @GetMapping("/merge-preview")
    public Map<String, Object> mergePreview(@RequestParam long primaryId, @RequestParam long secondaryId) {
        if (primaryId == secondaryId) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pick two different clients");
        Number bp = requireClient(primaryId), bs = requireClient(secondaryId);
        if (bp.longValue() != bs.longValue()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Clients belong to different salons");
        }
        List<String> tables = jdbc.queryForList("SELECT DISTINCT c.table_name FROM information_schema.columns c "
                + "JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE' "
                + "WHERE c.table_schema = current_schema() AND c.column_name = 'client_id' ORDER BY 1", String.class);
        List<Map<String, Object>> moves = new ArrayList<>();
        for (String table : tables) {
            if (!table.matches("[a-z_0-9]+")) continue;
            Long n = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE client_id = ?", Long.class, secondaryId);
            if (n != null && n > 0) moves.add(Map.of("table", table, "rows", n));
        }
        return Map.of("primary", get(primaryId), "secondary", get(secondaryId), "moves", moves);
    }

    @PutMapping("/{id}")
    @Transactional
    public Map<String, Object> edit(@PathVariable long id, @RequestBody Map<String, Object> body) {
        requireClient(id);
        String first = text(body.get("firstName"));
        if (body.containsKey("firstName") && (first == null || first.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "firstName is required");
        }
        jdbc.update("UPDATE clients SET first_name = COALESCE(?, first_name), "
                + "last_name = CASE WHEN ? THEN ? ELSE last_name END, "
                + "email = CASE WHEN ? THEN ? ELSE email END, "
                + "phone = CASE WHEN ? THEN ? ELSE phone END, "
                + "birthday = CASE WHEN ? THEN CAST(? AS date) ELSE birthday END, "
                + "notes = CASE WHEN ? THEN ? ELSE notes END, updated_at = NOW() WHERE id = ?",
                first,
                body.containsKey("lastName"), text(body.get("lastName")),
                body.containsKey("email"), blankToNull(text(body.get("email"))),
                body.containsKey("phone"), blankToNull(text(body.get("phone"))),
                body.containsKey("birthday"), blankToNull(text(body.get("birthday"))),
                body.containsKey("notes"), text(body.get("notes")),
                id);
        audit.record(null, null, "PUT", "client", String.valueOf(id), "/api/admin/clients/" + id, 200, "Admin edited client record");
        return Map.of("id", id, "updated", true);
    }

    /** Moves everything of {@code secondaryId} onto {@code primaryId} (same salon), then removes the duplicate. */
    @PostMapping("/merge")
    @Transactional
    public Map<String, Object> merge(@RequestBody Map<String, Object> body) {
        long primary = longOf(body.get("primaryId"));
        long secondary = longOf(body.get("secondaryId"));
        if (primary == secondary) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pick two different clients");
        Number bp = requireClient(primary), bs = requireClient(secondary);
        if (bp.longValue() != bs.longValue()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Clients belong to different salons");
        }
        // Blank fields of the primary are filled from the duplicate.
        jdbc.update("UPDATE clients p SET email = COALESCE(NULLIF(p.email, ''), s.email), phone = COALESCE(NULLIF(p.phone, ''), s.phone), "
                + "birthday = COALESCE(p.birthday, s.birthday), notes = CASE WHEN COALESCE(p.notes, '') = '' THEN s.notes "
                + "WHEN COALESCE(s.notes, '') = '' THEN p.notes ELSE p.notes || E'\\n' || s.notes END, updated_at = NOW() "
                + "FROM clients s WHERE p.id = ? AND s.id = ?", primary, secondary);
        List<String> tables = jdbc.queryForList("SELECT DISTINCT c.table_name FROM information_schema.columns c "
                + "JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE' "
                + "WHERE c.table_schema = current_schema() AND c.column_name = 'client_id' ORDER BY 1", String.class);
        List<String> moved = new ArrayList<>(), skipped = new ArrayList<>();
        for (String table : tables) {
            if (!table.matches("[a-z_0-9]+")) continue;
            Boolean ok = jdbc.execute((java.sql.Connection con) -> {
                Savepoint sp = con.setSavepoint();
                try (var ps = con.prepareStatement("UPDATE " + table + " SET client_id = ? WHERE client_id = ?")) {
                    ps.setLong(1, primary);
                    ps.setLong(2, secondary);
                    ps.executeUpdate();
                    return true;
                } catch (java.sql.SQLException e) {
                    con.rollback(sp);   // e.g. one row per client: the primary already has its own
                    return false;
                }
            });
            (Boolean.TRUE.equals(ok) ? moved : skipped).add(table);
        }
        jdbc.update("DELETE FROM clients WHERE id = ?", secondary);
        audit.record(null, null, "POST", "client", String.valueOf(primary), "/api/admin/clients/merge", 200,
                "Admin merged client " + secondary + " into " + primary);
        return Map.of("primaryId", primary, "merged", secondary, "moved", moved, "skipped", skipped);
    }

    private Number requireClient(long id) {
        List<Number> r = jdbc.queryForList("SELECT business_id FROM clients WHERE id = ?", Number.class, id);
        if (r.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        return r.get(0);
    }

    private static String text(Object o) { return o == null ? null : String.valueOf(o).trim(); }
    private static String blankToNull(String s) { return s == null || s.isBlank() ? null : s; }
    private static long longOf(Object o) {
        try { return Long.parseLong(String.valueOf(o)); }
        catch (NumberFormatException e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid client id"); }
    }
}

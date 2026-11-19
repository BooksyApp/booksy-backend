package com.booksy.reports.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.reports.service.ReportQueryBuilder.Query;

/** FG-W5-07: runs a report definition for one salon, and keeps the salon's saved reports. */
@Service
public class ReportService {

    static final int MAX_SAVED = 50;
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    private final JdbcTemplate jdbc;
    private final PublicIds publicIds;

    /** What the hub sends and what is saved: staff and service are public ids (UUID). */
    public record Definition(String dataset, List<String> columns, String groupBy, LocalDate from, LocalDate to,
                             String staffId, String serviceId, List<String> statuses, List<String> sources) {}

    public ReportService(JdbcTemplate jdbc, PublicIds publicIds) {
        this.jdbc = jdbc;
        this.publicIds = publicIds;
    }

    /** Resolves the ids inside this salon (another salon's id is refused) and builds the statement. */
    Query compile(long businessId, Definition d) {
        Long staff = resolve(PublicIdKind.STAFF, d.staffId(), businessId, "staff member");
        Long service = resolve(PublicIdKind.SERVICE, d.serviceId(), businessId, "service");
        return ReportQueryBuilder.build(businessId, new ReportQueryBuilder.Request(d.dataset(), d.columns(),
                d.groupBy(), d.from(), d.to(), staff, service, d.statuses(), d.sources()), LocalDate.now());
    }

    private Long resolve(PublicIdKind kind, String raw, long businessId, String what) {
        if (raw == null || raw.isBlank()) return null;
        IdRef ref = IdRef.parse(raw.trim());
        if (ref == null || !ref.isUuid()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown " + what);
        try {
            return publicIds.resolve(kind, ref.uuid(), businessId);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown " + what);
        }
    }

    public Map<String, Object> run(long businessId, Definition d) {
        Query q = compile(businessId, d);
        // A bounded read: a time limit, and one row more than we show so "truncated" is honest.
        JdbcTemplate bounded = new JdbcTemplate(jdbc.getDataSource());
        bounded.setQueryTimeout(15);
        bounded.setMaxRows(ReportQueryBuilder.MAX_ROWS + 1);
        List<List<Object>> rows = bounded.query(q.sql(), (rs, n) -> {
            List<Object> row = new ArrayList<>(q.columns().size());
            for (int i = 1; i <= q.columns().size(); i++) row.add(cell(rs.getObject(i)));
            return row;
        }, q.args().toArray());
        boolean truncated = rows.size() > ReportQueryBuilder.MAX_ROWS;
        if (truncated) rows = rows.subList(0, ReportQueryBuilder.MAX_ROWS);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", q.columns().stream().map(c -> Map.of("key", c.key(), "label", c.label(), "type", c.type())).toList());
        out.put("rows", rows);
        out.put("truncated", truncated);
        return out;
    }

    private static Object cell(Object v) {
        if (v == null || v instanceof Number || v instanceof String || v instanceof Boolean) return v;
        return v.toString();   // dates, times
    }

    public List<Map<String, Object>> listSaved(long businessId) {
        return jdbc.query("SELECT id, name, definition::text AS definition, created_at FROM report_definitions "
                + "WHERE business_id = ? ORDER BY name", (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", UUID.class));
            m.put("name", rs.getString("name"));
            try {
                m.put("definition", MAPPER.readTree(rs.getString("definition")));
            } catch (java.io.IOException e) {
                m.put("definition", null);
            }
            m.put("createdAt", rs.getTimestamp("created_at").toInstant());
            return m;
        }, businessId);
    }

    public Map<String, Object> save(long businessId, String name, Definition d, Long userId) {
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Give the report a name (max 120 characters)");
        }
        compile(businessId, d);   // only a report that can run is saved; foreign ids are refused here too
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM report_definitions WHERE business_id = ?",
                Integer.class, businessId);
        if (count != null && count >= MAX_SAVED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "At most " + MAX_SAVED + " saved reports; delete one first");
        }
        String json;
        try {
            json = MAPPER.writeValueAsString(d);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The report could not be saved");
        }
        try {
            UUID id = jdbc.queryForObject("INSERT INTO report_definitions (business_id, name, definition, created_by) "
                    + "VALUES (?, ?, ?::jsonb, ?) RETURNING id", UUID.class, businessId, clean, json, userId);
            return Map.of("id", id, "name", clean);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A report with this name already exists");
        }
    }

    public void delete(long businessId, UUID id) {
        int n = jdbc.update("DELETE FROM report_definitions WHERE id = ? AND business_id = ?", id, businessId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
    }
}

package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W2-05 (rest): the salon's custom client fields (text, number, date, select), their values
 * on a client, and the client-list filter by tag and field. Everything is scoped to one
 * business; only public ids leave the server.
 */
@Service
public class ClientFieldService {

    private static final Set<String> TYPES = Set.of("TEXT", "NUMBER", "DATE", "SELECT");
    private static final int MAX_FIELDS = 30;
    private static final int MAX_OPTIONS = 20;

    private final JdbcTemplate jdbc;

    public ClientFieldService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> fields(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT public_id AS id, name, field_type AS type, options FROM client_field_defs "
                + "WHERE business_id = ? ORDER BY sort_order, id", businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(def(r.get("id"), (String) r.get("name"), (String) r.get("type"), (String) r.get("options")));
        }
        return out;
    }

    @Transactional
    public Map<String, Object> createField(long businessId, String name, String type, List<String> options) {
        String fieldName = cleanName(name);
        String fieldType = cleanType(type);
        String stored = cleanOptions(fieldType, options);
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM client_field_defs WHERE business_id = ?", Integer.class, businessId);
        if (count != null && count >= MAX_FIELDS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "At most " + MAX_FIELDS + " custom fields");
        }
        try {
            UUID id = jdbc.queryForObject(
                    "INSERT INTO client_field_defs (business_id, name, field_type, options, sort_order) "
                    + "VALUES (?,?,?,?,?) RETURNING public_id",
                    UUID.class, businessId, fieldName, fieldType, stored, count == null ? 0 : count);
            return def(id, fieldName, fieldType, stored);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A field with this name already exists");
        }
    }

    /** Rename a field and, for a select, replace its options. The type never changes. */
    @Transactional
    public Map<String, Object> updateField(long businessId, long fieldId, String name, List<String> options) {
        Map<String, Object> cur = fieldRow(businessId, fieldId);
        String fieldType = (String) cur.get("field_type");
        String fieldName = cleanName(name);
        String stored = "SELECT".equals(fieldType) ? cleanOptions(fieldType, options) : null;
        try {
            jdbc.update("UPDATE client_field_defs SET name = ?, options = ? WHERE id = ? AND business_id = ?",
                    fieldName, stored, fieldId, businessId);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A field with this name already exists");
        }
        return def(cur.get("public_id"), fieldName, fieldType, stored);
    }

    @Transactional
    public void deleteField(long businessId, long fieldId) {
        int rows = jdbc.update("DELETE FROM client_field_defs WHERE id = ? AND business_id = ?", fieldId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such field");
        }
    }

    /** Every field of the salon with this client's value (null when unset). */
    public List<Map<String, Object>> clientFields(long businessId, long clientId) {
        assertOwned(businessId, clientId);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT d.public_id AS id, d.name, d.field_type AS type, d.options, v.value "
                + "FROM client_field_defs d LEFT JOIN client_field_values v "
                + "ON v.field_id = d.id AND v.client_id = ? WHERE d.business_id = ? ORDER BY d.sort_order, d.id",
                clientId, businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> d = def(r.get("id"), (String) r.get("name"), (String) r.get("type"),
                    (String) r.get("options"));
            d.put("value", r.get("value"));
            out.add(d);
        }
        return out;
    }

    /** Sets values by field public id; a blank value clears it. Fields not mentioned stay as they are. */
    @Transactional
    public List<Map<String, Object>> setClientFields(long businessId, long clientId, Map<String, String> values) {
        assertOwned(businessId, clientId);
        for (Map.Entry<String, String> e : (values == null ? Map.<String, String>of() : values).entrySet()) {
            UUID publicId;
            try {
                publicId = UUID.fromString(e.getKey());
            } catch (RuntimeException ex) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown field: " + e.getKey());
            }
            List<Map<String, Object>> defs = jdbc.queryForList(
                    "SELECT id, field_type, options FROM client_field_defs WHERE business_id = ? AND public_id = ?",
                    businessId, publicId);
            if (defs.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown field: " + e.getKey());
            }
            long fieldId = ((Number) defs.get(0).get("id")).longValue();
            String raw = e.getValue() == null ? "" : e.getValue().trim();
            if (raw.isEmpty()) {
                jdbc.update("DELETE FROM client_field_values WHERE client_id = ? AND field_id = ?", clientId, fieldId);
                continue;
            }
            String value = checkedValue((String) defs.get(0).get("field_type"), (String) defs.get(0).get("options"), raw);
            jdbc.update("INSERT INTO client_field_values (client_id, field_id, value) VALUES (?,?,?) "
                    + "ON CONFLICT (client_id, field_id) DO UPDATE SET value = EXCLUDED.value",
                    clientId, fieldId, value);
        }
        return clientFields(businessId, clientId);
    }

    /**
     * Public ids of this salon's clients that carry the tag AND match the field. A field with
     * an empty value matches any client that has a value for it. Text matches by substring,
     * the other types by equality.
     */
    public List<UUID> filterClients(long businessId, String tagId, String fieldId, String value) {
        StringBuilder sql = new StringBuilder("SELECT c.public_id FROM clients c WHERE c.business_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(businessId);
        if (tagId != null && !tagId.isBlank()) {
            sql.append(" AND EXISTS (SELECT 1 FROM client_tag_links l JOIN client_tags t ON t.id = l.tag_id "
                    + "WHERE l.client_id = c.id AND t.business_id = c.business_id AND t.public_id = ?)");
            args.add(uuid(tagId, "tag"));
        }
        if (fieldId != null && !fieldId.isBlank()) {
            List<Map<String, Object>> defs = jdbc.queryForList(
                    "SELECT id, field_type FROM client_field_defs WHERE business_id = ? AND public_id = ?",
                    businessId, uuid(fieldId, "field"));
            if (defs.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown field");
            }
            String type = (String) defs.get(0).get("field_type");
            String wanted = value == null ? "" : value.trim();
            sql.append(" AND EXISTS (SELECT 1 FROM client_field_values v WHERE v.client_id = c.id AND v.field_id = ?");
            args.add(((Number) defs.get(0).get("id")).longValue());
            if (!wanted.isEmpty()) {
                if ("TEXT".equals(type)) {
                    sql.append(" AND LOWER(v.value) LIKE ? ESCAPE '\\'");
                    args.add("%" + wanted.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%");
                } else {
                    sql.append(" AND v.value = ?");
                    args.add(checkedValue(type, null, wanted));
                }
            }
            sql.append(")");
        }
        return jdbc.queryForList(sql.toString(), UUID.class, args.toArray());
    }

    // ------------------------------------------------------------------ helpers

    private static UUID uuid(String raw, String what) {
        try {
            return UUID.fromString(raw);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown " + what + ": " + raw);
        }
    }

    private static Map<String, Object> def(Object id, String name, String type, String options) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("type", type);
        m.put("options", options == null || options.isEmpty() ? List.of() : List.of(options.split("\n")));
        return m;
    }

    private Map<String, Object> fieldRow(long businessId, long fieldId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT public_id, field_type FROM client_field_defs WHERE id = ? AND business_id = ?",
                fieldId, businessId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such field");
        }
        return rows.get(0);
    }

    private static String cleanName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() || n.length() > 60) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A field needs a name of 1 to 60 characters");
        }
        return n;
    }

    private static String cleanType(String type) {
        String t = type == null ? "" : type.trim().toUpperCase();
        if (!TYPES.contains(t)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Type must be TEXT, NUMBER, DATE or SELECT");
        }
        return t;
    }

    /** Select options, newline-joined for storage; null for the other types. */
    private static String cleanOptions(String type, List<String> options) {
        if (!"SELECT".equals(type)) {
            return null;
        }
        List<String> clean = new ArrayList<>();
        for (String o : options == null ? List.<String>of() : options) {
            String v = o == null ? "" : o.trim();
            if (v.isEmpty() || clean.contains(v)) continue;
            if (v.length() > 40 || v.contains("\n")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An option is 1 to 40 characters");
            }
            clean.add(v);
        }
        if (clean.isEmpty() || clean.size() > MAX_OPTIONS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A select needs 1 to " + MAX_OPTIONS + " options");
        }
        return String.join("\n", clean);
    }

    /** The value in its stored form, or 400 when it does not fit the field's type. */
    static String checkedValue(String type, String options, String raw) {
        if (raw.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A value is up to 500 characters");
        }
        try {
            switch (type) {
                case "NUMBER":
                    return new BigDecimal(raw.replace(',', '.')).stripTrailingZeros().toPlainString();
                case "DATE":
                    return LocalDate.parse(raw).toString();
                case "SELECT":
                    if (options != null && !List.of(options.split("\n")).contains(raw)) {
                        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Not one of the field's options");
                    }
                    return raw;
                default:
                    return raw;
            }
        } catch (NumberFormatException | java.time.format.DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Value does not fit the field type");
        }
    }

    private void assertOwned(long businessId, long clientId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM clients WHERE id = ? AND business_id = ?", Integer.class, clientId, businessId);
        if (n == null || n == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such client");
        }
    }
}

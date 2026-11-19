package com.booksy.booking.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W5-08: clients shared across one owner's salons. Every query is bounded to the salons
 * of the same owner (businesses.owner_id) and to the owner having switched sharing on. The
 * salon being worked in is checked by the tenant filter (?businessId=); the owner is read
 * from that salon, never from the request body.
 */
@Service
public class SharedClientService {

    private final JdbcTemplate jdbc;

    public SharedClientService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean isSharing(long ownerUserId) {
        Boolean v = jdbc.queryForObject(
                "SELECT COALESCE((SELECT share_clients FROM owner_client_sharing WHERE owner_id = ?), FALSE)",
                Boolean.class, ownerUserId);
        return Boolean.TRUE.equals(v);
    }

    public void setSharing(long ownerUserId, boolean share) {
        jdbc.update("INSERT INTO owner_client_sharing (owner_id, share_clients, updated_at) VALUES (?, ?, NOW()) "
                + "ON CONFLICT (owner_id) DO UPDATE SET share_clients = EXCLUDED.share_clients, updated_at = NOW()",
                ownerUserId, share);
    }

    /** Clients of the other salons of this salon's owner, when that owner shares. Name, contact, notes, visit summary. */
    public List<Map<String, Object>> search(long businessId, String query) {
        String q = query == null ? "" : query.trim().toLowerCase();
        String pattern = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.id, c.first_name, c.last_name, c.phone, c.email, c.notes, "
                        + "src.id AS salon_id, src.name AS salon_name, "
                        + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = c.business_id AND a.client_id = c.id AND a.status = 'COMPLETED') AS visits, "
                        + "(SELECT MAX(a.appointment_date) FROM appointments a WHERE a.business_id = c.business_id AND a.client_id = c.id AND a.status = 'COMPLETED') AS last_visit, "
                        + "EXISTS (SELECT 1 FROM clients l WHERE l.business_id = dst.id AND l.shared_from_client_id = c.id) AS already_added "
                        + "FROM businesses dst "
                        + "JOIN businesses src ON src.owner_id = dst.owner_id AND src.id <> dst.id "
                        + "JOIN clients c ON c.business_id = src.id "
                        + "WHERE dst.id = ? "
                        + "AND EXISTS (SELECT 1 FROM owner_client_sharing s WHERE s.owner_id = dst.owner_id AND s.share_clients) "
                        + "AND COALESCE(c.status, 'ACTIVE') <> 'DELETED' "
                        + "AND (LOWER(c.first_name || ' ' || COALESCE(c.last_name, '')) LIKE ? ESCAPE '\\' "
                        + "  OR LOWER(COALESCE(c.phone, '')) LIKE ? ESCAPE '\\' "
                        + "  OR LOWER(COALESCE(c.email, '')) LIKE ? ESCAPE '\\') "
                        + "ORDER BY c.first_name, c.id LIMIT 30",
                businessId, pattern, pattern, pattern);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.get("id"));
            m.put("firstName", r.get("first_name"));
            m.put("lastName", r.get("last_name"));
            m.put("phone", r.get("phone"));
            m.put("email", r.get("email"));
            m.put("notes", r.get("notes"));
            m.put("salonId", r.get("salon_id"));
            m.put("salonName", r.get("salon_name"));
            m.put("visits", r.get("visits"));
            m.put("lastVisit", r.get("last_visit"));
            m.put("alreadyAdded", Boolean.TRUE.equals(r.get("already_added")));
            out.add(m);
        }
        return out;
    }

    /**
     * Adds a shared client to this salon as its own row (linked to the source), so the normal
     * booking flow can book them here. Refused unless the source salon and this salon belong
     * to the same owner and that owner shares. Returns the local client id.
     */
    public long adopt(long businessId, long sourceClientId) {
        List<Long> existing = jdbc.queryForList(
                "SELECT id FROM clients WHERE business_id = ? AND shared_from_client_id = ?", Long.class, businessId, sourceClientId);
        if (!existing.isEmpty()) return existing.get(0);
        List<Long> created = jdbc.queryForList(
                "INSERT INTO clients (business_id, first_name, last_name, email, phone, notes, shared_from_client_id, created_at, updated_at) "
                        + "SELECT dst.id, c.first_name, c.last_name, c.email, c.phone, c.notes, c.id, NOW(), NOW() "
                        + "FROM clients c "
                        + "JOIN businesses src ON src.id = c.business_id "
                        + "JOIN businesses dst ON dst.id = ? AND dst.owner_id = src.owner_id AND dst.id <> src.id "
                        + "WHERE c.id = ? AND COALESCE(c.status, 'ACTIVE') <> 'DELETED' "
                        + "AND EXISTS (SELECT 1 FROM owner_client_sharing s WHERE s.owner_id = dst.owner_id AND s.share_clients) "
                        + "RETURNING id",
                Long.class, businessId, sourceClientId);
        if (created.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        return created.get(0);
    }
}

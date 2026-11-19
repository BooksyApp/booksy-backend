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
        return search(businessId, query, false);
    }

    /**
     * The one client list across the owner's salons: with {@code includeOwn} this salon's own
     * clients are listed too (marked {@code ownSalon}), so the owner searches everything in one place.
     */
    public List<Map<String, Object>> search(long businessId, String query, boolean includeOwn) {
        String q = query == null ? "" : query.trim().toLowerCase();
        String pattern = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT c.id, c.first_name, c.last_name, c.phone, c.email, c.notes, "
                        + "src.id AS salon_id, src.name AS salon_name, "
                        + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = c.business_id AND a.client_id = c.id AND a.status = 'COMPLETED') AS visits, "
                        + "(SELECT MAX(a.appointment_date) FROM appointments a WHERE a.business_id = c.business_id AND a.client_id = c.id AND a.status = 'COMPLETED') AS last_visit, "
                        + "EXISTS (SELECT 1 FROM clients l WHERE l.business_id = dst.id AND l.shared_from_client_id = c.id) AS already_added "
                        + "FROM businesses dst "
                        + "JOIN businesses src ON src.owner_id = dst.owner_id AND (src.id <> dst.id OR ?) "
                        + "JOIN clients c ON c.business_id = src.id "
                        + "WHERE dst.id = ? "
                        + "AND EXISTS (SELECT 1 FROM owner_client_sharing s WHERE s.owner_id = dst.owner_id AND s.share_clients) "
                        + "AND COALESCE(c.status, 'ACTIVE') <> 'DELETED' "
                        + "AND (LOWER(c.first_name || ' ' || COALESCE(c.last_name, '')) LIKE ? ESCAPE '\\' "
                        + "  OR LOWER(COALESCE(c.phone, '')) LIKE ? ESCAPE '\\' "
                        + "  OR LOWER(COALESCE(c.email, '')) LIKE ? ESCAPE '\\') "
                        + "ORDER BY c.first_name, c.id LIMIT 30",
                includeOwn, businessId, pattern, pattern, pattern);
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
            m.put("ownSalon", r.get("salon_id") instanceof Number n && n.longValue() == businessId);
            out.add(m);
        }
        return out;
    }

    /**
     * One client's visits across the owner's salons, newest first, each with its salon's name.
     * The client is named in {@code businessId} (a row of that salon); the same person in the
     * owner's other salons is found by the adoption link or an equal e-mail / phone. Only when
     * the owner shares; otherwise just this salon's own visits come back.
     */
    public List<Map<String, Object>> ownerVisits(long businessId, long clientId) {
        return jdbc.queryForList(
                "WITH me AS (SELECT c.id, c.shared_from_client_id AS src, LOWER(COALESCE(c.email, '')) AS email, "
                        + "  regexp_replace(COALESCE(c.phone, ''), '[^0-9]', '', 'g') AS ph, b.owner_id "
                        + "  FROM clients c JOIN businesses b ON b.id = c.business_id "
                        + "  WHERE c.id = ? AND c.business_id = ?), "
                        + "sharing AS (SELECT EXISTS (SELECT 1 FROM owner_client_sharing s, me WHERE s.owner_id = me.owner_id AND s.share_clients) AS on_), "
                        + "same AS (SELECT c2.id FROM clients c2 JOIN businesses b2 ON b2.id = c2.business_id, me, sharing "
                        + "  WHERE c2.id = me.id OR (sharing.on_ AND b2.owner_id = me.owner_id AND COALESCE(c2.status, 'ACTIVE') <> 'DELETED' AND ("
                        + "    c2.shared_from_client_id = me.id OR c2.id = me.src "
                        + "    OR (me.src IS NOT NULL AND c2.shared_from_client_id = me.src) "
                        + "    OR (me.email <> '' AND LOWER(COALESCE(c2.email, '')) = me.email) "
                        + "    OR (length(me.ph) >= 7 AND regexp_replace(COALESCE(c2.phone, ''), '[^0-9]', '', 'g') = me.ph)))) "
                        + "SELECT a.appointment_date, a.start_time, a.end_time, a.status, a.price, "
                        + "  s.name AS service_name, st.name AS staff_name, bz.id AS salon_id, bz.name AS salon_name "
                        + "FROM appointments a "
                        + "JOIN same ON same.id = a.client_id "
                        + "JOIN businesses bz ON bz.id = a.business_id "
                        + "LEFT JOIN services s ON s.id = a.service_id "
                        + "LEFT JOIN staff st ON st.id = a.staff_id "
                        + "ORDER BY a.appointment_date DESC, a.start_time DESC LIMIT 200",
                clientId, businessId);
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

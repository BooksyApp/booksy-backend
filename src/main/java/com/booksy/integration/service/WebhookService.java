package com.booksy.integration.service;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** FG-W5-11: a salon's webhook endpoints, and the log of what was sent to them. */
@Service
public class WebhookService {

    public static final List<String> EVENTS = List.of(
            "booking.created", "booking.updated", "booking.cancelled", "client.created");
    static final int MAX_ENDPOINTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final OutboundUrlGuard guard;

    @org.springframework.beans.factory.annotation.Autowired
    public WebhookService(JdbcTemplate jdbc) {
        this(jdbc, new OutboundUrlGuard());
    }

    WebhookService(JdbcTemplate jdbc, OutboundUrlGuard guard) {
        this.jdbc = jdbc;
        this.guard = guard;
    }

    static Set<String> validEvents(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Pick at least one event");
        }
        Set<String> out = new LinkedHashSet<>();
        for (String e : requested) {
            if (!EVENTS.contains(e)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown event: " + e);
        }
        for (String e : EVENTS) if (requested.contains(e)) out.add(e);
        return out;
    }

    private String checkedUrl(String url) {
        try {
            return guard.check(url).toString();
        } catch (OutboundUrlGuard.Blocked b) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, b.getMessage());
        }
    }

    public List<Map<String, Object>> list(long businessId) {
        return jdbc.query("SELECT id, url, events, active, created_at, "
                + "(SELECT COUNT(*) FROM webhook_deliveries d WHERE d.endpoint_id = e.id AND d.status = 'FAILED') AS failed "
                + "FROM webhook_endpoints e WHERE business_id = ? ORDER BY created_at DESC", (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", UUID.class));
            m.put("url", rs.getString("url"));
            m.put("events", ApiKeyService.textArray(rs.getArray("events")));
            m.put("active", rs.getBoolean("active"));
            m.put("createdAt", rs.getObject("created_at", java.time.OffsetDateTime.class));
            m.put("failedDeliveries", rs.getLong("failed"));
            return m;
        }, businessId);
    }

    /** The signing secret appears in this answer only. */
    public Map<String, Object> create(long businessId, String url, List<String> events) {
        Set<String> ev = validEvents(events);
        String clean = checkedUrl(url);
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM webhook_endpoints WHERE business_id = ?",
                Integer.class, businessId);
        if (count != null && count >= MAX_ENDPOINTS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "At most " + MAX_ENDPOINTS + " webhooks; delete one first");
        }
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String secret = "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        UUID id = jdbc.queryForObject(
                "INSERT INTO webhook_endpoints (business_id, url, events, secret) VALUES (?, ?, ?, ?) RETURNING id",
                UUID.class, businessId, clean, ev.toArray(new String[0]), secret);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("url", clean);
        out.put("events", List.copyOf(ev));
        out.put("active", true);
        out.put("secret", secret);
        return out;
    }

    public void update(long businessId, UUID id, List<String> events, Boolean active) {
        Set<String> ev = validEvents(events);
        int n = jdbc.update("UPDATE webhook_endpoints SET events = ?, active = COALESCE(?, active) "
                + "WHERE id = ? AND business_id = ?", ev.toArray(new String[0]), active, id, businessId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Webhook not found");
    }

    public void delete(long businessId, UUID id) {
        int n = jdbc.update("DELETE FROM webhook_endpoints WHERE id = ? AND business_id = ?", id, businessId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Webhook not found");
    }

    /** Queues a "ping" so the owner can see the receiver answer. */
    public void sendTest(long businessId, UUID id) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM webhook_endpoints WHERE id = ? AND business_id = ?",
                Integer.class, id, businessId);
        if (n == null || n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Webhook not found");
        jdbc.update("INSERT INTO webhook_deliveries (endpoint_id, business_id, event_type, payload) "
                + "VALUES (?, ?, 'ping', '{\"message\":\"Test event from booqi\"}'::jsonb)", id, businessId);
    }

    public List<Map<String, Object>> deliveries(long businessId, UUID endpointId, int limit) {
        return jdbc.query("SELECT d.id, d.event_type, d.status, d.attempts, d.last_status_code, d.last_error, "
                + "d.created_at, d.delivered_at, d.next_attempt_at FROM webhook_deliveries d "
                + "WHERE d.endpoint_id = ? AND d.business_id = ? ORDER BY d.created_at DESC LIMIT ?", (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", UUID.class));
            m.put("event", rs.getString("event_type"));
            m.put("status", rs.getString("status"));
            m.put("attempts", rs.getInt("attempts"));
            m.put("statusCode", (Integer) rs.getObject("last_status_code"));
            m.put("error", rs.getString("last_error"));
            m.put("createdAt", rs.getObject("created_at", java.time.OffsetDateTime.class));
            m.put("deliveredAt", rs.getObject("delivered_at", java.time.OffsetDateTime.class));
            m.put("nextAttemptAt", "PENDING".equals(rs.getString("status"))
                    ? rs.getObject("next_attempt_at", java.time.OffsetDateTime.class) : null);
            return m;
        }, endpointId, businessId, Math.max(1, Math.min(limit, 200)));
    }
}

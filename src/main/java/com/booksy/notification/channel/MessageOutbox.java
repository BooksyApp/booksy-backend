package com.booksy.notification.channel;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Writes and reads message_outbox: the test sink's messages and the delivery log of real providers. */
@Component
public class MessageOutbox {

    private final JdbcTemplate jdbc;

    public MessageOutbox(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(Long businessId, String channel, String provider, String kind, String recipient, String body,
                       String templateName, String templateParams, String encoding, int segments, String status,
                       String error, Long bookingId) {
        try {
            jdbc.update("INSERT INTO message_outbox (business_id, channel, provider, kind, recipient, body, template_name, "
                    + "template_params, encoding, segments, status, error, booking_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    businessId, channel, provider, kind, recipient, body, templateName, templateParams, encoding,
                    segments, status, error == null ? null : error.substring(0, Math.min(300, error.length())), bookingId);
        } catch (Exception e) {
            // The outbox is a record; losing a row must never undo or block the send.
        }
    }

    public List<Map<String, Object>> recent(Long businessId, String channel, int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        StringBuilder sql = new StringBuilder("SELECT o.id, o.business_id, b.name AS business_name, o.channel, o.provider, o.kind, "
                + "o.recipient, o.body, o.template_name, o.encoding, o.segments, o.status, o.error, o.booking_id, o.created_at "
                + "FROM message_outbox o LEFT JOIN businesses b ON b.id = o.business_id WHERE 1=1");
        java.util.List<Object> args = new java.util.ArrayList<>();
        if (businessId != null) { sql.append(" AND o.business_id = ?"); args.add(businessId); }
        if (channel != null && !channel.isBlank()) { sql.append(" AND o.channel = ?"); args.add(channel.toUpperCase()); }
        sql.append(" ORDER BY o.id DESC LIMIT ").append(n);
        return jdbc.queryForList(sql.toString(), args.toArray());
    }
}

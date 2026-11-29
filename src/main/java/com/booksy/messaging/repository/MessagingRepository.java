package com.booksy.messaging.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * SQL for message threads. Every lookup that serves a user takes the caller's id or the
 * path's salon id in the same statement as the public id, so a row outside the caller's scope
 * is simply not found.
 */
@Repository
@RequiredArgsConstructor
public class MessagingRepository {

    public static final String SIDE_CUSTOMER = "CUSTOMER";
    public static final String SIDE_SALON = "SALON";

    private static final String THREAD_COLS =
            "id, public_id, business_id, customer_user_id, customer_unread, salon_unread, last_message_at";

    private final JdbcTemplate jdbc;

    public record Thread(long id, UUID publicId, long businessId, long customerUserId, int customerUnread,
                         int salonUnread, LocalDateTime lastMessageAt) {
    }

    public record MessageRow(UUID publicId, String senderSide, String body, LocalDateTime createdAt) {
    }

    private static final RowMapper<Thread> THREAD = (rs, n) -> new Thread(
            rs.getLong("id"), rs.getObject("public_id", UUID.class), rs.getLong("business_id"),
            rs.getLong("customer_user_id"), rs.getInt("customer_unread"), rs.getInt("salon_unread"),
            rs.getObject("last_message_at", LocalDateTime.class));

    private static final RowMapper<MessageRow> MESSAGE = (rs, n) -> new MessageRow(
            rs.getObject("public_id", UUID.class), rs.getString("sender_side"), rs.getString("body"),
            rs.getObject("created_at", LocalDateTime.class));

    public Optional<Map<String, Object>> user(long userId) {
        return first(jdbc.queryForList(
                "SELECT id, email, role, first_name, last_name, preferred_locale FROM users WHERE id = ?", userId));
    }

    public Optional<Map<String, Object>> business(long businessId) {
        return first(jdbc.queryForList(
                "SELECT b.id, b.public_id, b.name, u.email AS owner_email FROM businesses b "
                        + "LEFT JOIN users u ON u.id = b.owner_id WHERE b.id = ?", businessId));
    }

    /** Creates the thread for (salon, customer) once, then returns it. */
    public Thread ensureThread(long businessId, long customerUserId) {
        return jdbc.queryForObject(
                "INSERT INTO message_threads (business_id, customer_user_id) VALUES (?, ?) "
                        + "ON CONFLICT (business_id, customer_user_id) DO UPDATE SET updated_at = message_threads.updated_at "
                        + "RETURNING " + THREAD_COLS,
                THREAD, businessId, customerUserId);
    }

    public Optional<Thread> customerThread(long customerUserId, UUID publicId) {
        return first(jdbc.query("SELECT " + THREAD_COLS + " FROM message_threads "
                + "WHERE public_id = ? AND customer_user_id = ?", THREAD, publicId, customerUserId));
    }

    public Optional<Thread> salonThread(long businessId, UUID publicId) {
        return first(jdbc.query("SELECT " + THREAD_COLS + " FROM message_threads "
                + "WHERE public_id = ? AND business_id = ?", THREAD, publicId, businessId));
    }

    public List<Map<String, Object>> customerConversations(long customerUserId) {
        return jdbc.queryForList(
                "SELECT t.public_id, t.business_id, t.customer_unread AS unread, t.last_message_at, b.name AS salon_name "
                        + "FROM message_threads t JOIN businesses b ON b.id = t.business_id "
                        + "WHERE t.customer_user_id = ? AND t.last_message_at IS NOT NULL "
                        + "ORDER BY t.last_message_at DESC LIMIT 200", customerUserId);
    }

    public int customerUnreadTotal(long customerUserId) {
        Integer n = jdbc.queryForObject("SELECT COALESCE(SUM(customer_unread), 0) FROM message_threads "
                + "WHERE customer_user_id = ? AND last_message_at IS NOT NULL", Integer.class, customerUserId);
        return n == null ? 0 : n;
    }

    public int markAllCustomerRead(long customerUserId) {
        return jdbc.update("UPDATE message_threads SET customer_unread = 0 WHERE customer_user_id = ? AND customer_unread <> 0",
                customerUserId);
    }

    public List<Map<String, Object>> salonConversations(long businessId) {
        return jdbc.queryForList(
                "SELECT t.public_id, t.salon_unread AS unread, t.last_message_at, "
                        + "u.first_name, u.last_name, u.email FROM message_threads t "
                        + "JOIN users u ON u.id = t.customer_user_id "
                        + "WHERE t.business_id = ? AND t.last_message_at IS NOT NULL "
                        + "ORDER BY t.last_message_at DESC LIMIT 200", businessId);
    }

    /** The latest 200 messages, oldest first. */
    public List<MessageRow> messages(long threadId) {
        return jdbc.query(
                "SELECT * FROM (SELECT public_id, sender_side, body, created_at, id FROM message_thread_messages "
                        + "WHERE thread_id = ? ORDER BY id DESC LIMIT 200) recent ORDER BY id ASC",
                MESSAGE, threadId);
    }

    public MessageRow insertMessage(long threadId, long businessId, String side, long senderUserId, String body) {
        return jdbc.queryForObject(
                "INSERT INTO message_thread_messages (thread_id, business_id, sender_side, sender_user_id, body) "
                        + "VALUES (?, ?, ?, ?, ?) RETURNING public_id, sender_side, body, created_at",
                MESSAGE, threadId, businessId, side, senderUserId, body);
    }

    /** A message lands: the other side gets one more unread, and the thread's clock moves. */
    public void noteSent(long threadId, String senderSide) {
        String column = SIDE_CUSTOMER.equals(senderSide) ? "salon_unread" : "customer_unread";
        jdbc.update("UPDATE message_threads SET " + column + " = " + column + " + 1, "
                + "last_message_at = NOW(), updated_at = NOW() WHERE id = ?", threadId);
    }

    public void markRead(long threadId, String readerSide) {
        String column = SIDE_CUSTOMER.equals(readerSide) ? "customer_unread" : "salon_unread";
        jdbc.update("UPDATE message_threads SET " + column + " = 0 WHERE id = ? AND " + column + " <> 0", threadId);
    }

    /**
     * Atomically claims the right to send an "you have a message" email to one side: succeeds
     * only when that side was last alerted more than 15 minutes ago (or never).
     */
    public boolean claimAlert(long threadId, String recipientSide) {
        String column = SIDE_CUSTOMER.equals(recipientSide) ? "last_alert_customer_at" : "last_alert_salon_at";
        return jdbc.update("UPDATE message_threads SET " + column + " = NOW() WHERE id = ? AND ("
                + column + " IS NULL OR " + column + " < NOW() - INTERVAL '15 minutes')", threadId) == 1;
    }

    public long messagesSentSince(long senderUserId, int hours) {
        Long n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM message_thread_messages WHERE sender_user_id = ? "
                        + "AND created_at > NOW() - (? * INTERVAL '1 hour')", Long.class, senderUserId, hours);
        return n == null ? 0 : n;
    }

    public UUID insertReport(long threadId, long businessId, String side, long reporterUserId, String reason) {
        return jdbc.queryForObject(
                "INSERT INTO message_reports (thread_id, business_id, reporter_side, reporter_user_id, reason) "
                        + "VALUES (?, ?, ?, ?, ?) RETURNING public_id",
                UUID.class, threadId, businessId, side, reporterUserId, reason);
    }

    public List<Map<String, Object>> reports(int limit) {
        return jdbc.queryForList(
                "SELECT r.public_id, t.public_id AS conversation_id, b.name AS salon_name, "
                        + "r.reporter_side, r.reason, r.created_at "
                        + "FROM message_reports r JOIN message_threads t ON t.id = r.thread_id "
                        + "JOIN businesses b ON b.id = r.business_id ORDER BY r.created_at DESC LIMIT ?", limit);
    }

    private static <T> Optional<T> first(List<T> rows) {
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }
}

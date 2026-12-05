package com.booksy.support.repository;

import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import com.booksy.support.model.AuthorType;
import com.booksy.support.model.RequesterType;
import com.booksy.support.model.SupportMessage;
import com.booksy.support.model.SupportTicket;
import com.booksy.support.model.TicketCategory;
import com.booksy.support.model.TicketPriority;
import com.booksy.support.model.TicketStatus;

/** Plain SQL over {@code support_tickets} / {@code support_messages}, like the rest of the back-office code. */
@Repository
@RequiredArgsConstructor
public class SupportTicketRepository {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String COLS = "t.id, t.ref, t.requester_type, t.user_id, t.business_id, t.email, t.name, "
            + "t.category, t.subject, t.status, t.priority, t.assignee, t.related_booking_id, t.locale, "
            + "t.last_author_type, t.last_message_at, t.created_at, t.updated_at, t.resolved_at";

    private final JdbcTemplate jdbc;

    private static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    private static Long lng(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    static final RowMapper<SupportTicket> TICKET = (rs, n) -> new SupportTicket(
            rs.getLong("id"), rs.getString("ref"), RequesterType.valueOf(rs.getString("requester_type")),
            lng(rs, "user_id"), lng(rs, "business_id"), rs.getString("email"), rs.getString("name"),
            TicketCategory.valueOf(rs.getString("category")), rs.getString("subject"),
            TicketStatus.valueOf(rs.getString("status")), TicketPriority.valueOf(rs.getString("priority")),
            rs.getString("assignee"), lng(rs, "related_booking_id"), rs.getString("locale"),
            AuthorType.valueOf(rs.getString("last_author_type")),
            ts(rs, "last_message_at"), ts(rs, "created_at"), ts(rs, "updated_at"), ts(rs, "resolved_at"));

    static final RowMapper<SupportMessage> MESSAGE = (rs, n) -> new SupportMessage(
            rs.getLong("id"), rs.getObject("public_id", java.util.UUID.class), rs.getLong("ticket_id"), AuthorType.valueOf(rs.getString("author_type")),
            lng(rs, "author_id"), rs.getString("author_name"), rs.getString("body"),
            rs.getBoolean("internal"), ts(rs, "created_at"));

    /** Inserts with a fresh public reference (BQ-48213); a collision just draws another number. */
    public SupportTicket insert(RequesterType type, Long userId, Long businessId, String email, String name,
                                TicketCategory category, String subject, Long bookingId, String locale) {
        for (int attempt = 0; attempt < 8; attempt++) {
            String ref = "BQ-" + (10000 + RANDOM.nextInt(90000));
            try {
                Long id = jdbc.queryForObject(
                        "INSERT INTO support_tickets (ref, requester_type, user_id, business_id, email, name, category, "
                        + "subject, related_booking_id, locale) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                        Long.class, ref, type.name(), userId, businessId, email, name, category.name(), subject,
                        bookingId, locale);
                return findById(id).orElseThrow();
            } catch (DuplicateKeyException e) {
                // try another ref
            }
        }
        throw new IllegalStateException("Could not allocate a ticket reference");
    }

    public SupportMessage addMessage(long ticketId, AuthorType type, Long authorId, String authorName, String body,
                                     boolean internal) {
        return jdbc.queryForObject(
                "INSERT INTO support_messages (ticket_id, author_type, author_id, author_name, body, internal) "
                + "VALUES (?,?,?,?,?,?) RETURNING id, public_id, ticket_id, author_type, author_id, author_name, body, internal, created_at",
                MESSAGE, ticketId, type.name(), authorId, authorName, body, internal);
    }

    /** Records that a public message arrived: bumps the activity clock and who spoke last. */
    public void touch(long ticketId, AuthorType lastAuthor, TicketStatus status) {
        jdbc.update("UPDATE support_tickets SET last_author_type = ?, last_message_at = now(), updated_at = now(), "
                + "status = ?, resolved_at = CASE WHEN ? THEN COALESCE(resolved_at, now()) ELSE NULL END WHERE id = ?",
                lastAuthor.name(), status.name(),
                status == TicketStatus.RESOLVED || status == TicketStatus.CLOSED, ticketId);
    }

    public void update(long ticketId, TicketStatus status, TicketPriority priority, String assignee) {
        jdbc.update("UPDATE support_tickets SET status = ?, priority = ?, assignee = ?, updated_at = now(), "
                + "resolved_at = CASE WHEN ? THEN COALESCE(resolved_at, now()) ELSE NULL END WHERE id = ?",
                status.name(), priority.name(), assignee,
                status == TicketStatus.RESOLVED || status == TicketStatus.CLOSED, ticketId);
    }

    public Optional<SupportTicket> findById(long id) {
        return jdbc.query("SELECT " + COLS + " FROM support_tickets t WHERE t.id = ?", TICKET, id).stream().findFirst();
    }

    public Optional<SupportTicket> findByRef(String ref) {
        if (ref == null) return Optional.empty();
        return jdbc.query("SELECT " + COLS + " FROM support_tickets t WHERE t.ref = ?", TICKET,
                ref.trim().toUpperCase()).stream().findFirst();
    }

    /**
     * Tickets a signed-in user may see: the ones they opened, plus, for a salon owner, the
     * ones their own team opened. A customer's ticket that merely mentions a salon's booking
     * carries that salon's business id, so the second clause is limited to salon-side requesters.
     */
    public List<SupportTicket> listVisible(long userId, List<Long> ownedBusinessIds) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM support_tickets t WHERE (t.user_id = ?");
        args.add(userId);
        if (!ownedBusinessIds.isEmpty()) {
            sql.append(" OR (t.business_id IN (")
               .append(String.join(",", ownedBusinessIds.stream().map(x -> "?").toList()))
               .append(") AND t.requester_type IN ('BUSINESS_OWNER','STAFF'))");
            args.addAll(ownedBusinessIds);
        }
        sql.append(") ORDER BY t.last_message_at DESC LIMIT 200");
        return jdbc.query(sql.toString(), TICKET, args.toArray());
    }

    public List<SupportMessage> messages(long ticketId, boolean includeInternal) {
        return jdbc.query("SELECT id, public_id, ticket_id, author_type, author_id, author_name, body, internal, created_at "
                + "FROM support_messages WHERE ticket_id = ?" + (includeInternal ? "" : " AND internal = FALSE")
                + " ORDER BY created_at, id", MESSAGE, ticketId);
    }

    public int messageCount(long ticketId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM support_messages WHERE ticket_id = ?",
                Integer.class, ticketId);
        return n == null ? 0 : n;
    }

    // ----- things the service resolves from other modules' tables, read-only -----

    public List<Long> ownedBusinessIds(long userId) {
        return jdbc.queryForList("SELECT id FROM businesses WHERE owner_id = ? ORDER BY id", Long.class, userId);
    }

    public List<Long> staffBusinessIds(long userId) {
        return jdbc.queryForList("SELECT business_id FROM staff WHERE user_id = ? AND is_active = TRUE ORDER BY id",
                Long.class, userId);
    }

    public Optional<Map<String, Object>> userRow(long userId) {
        return jdbc.queryForList("SELECT email, first_name, last_name, role, business_id, preferred_locale "
                + "FROM users WHERE id = ?", userId).stream().findFirst();
    }

    /** The salon a booking belongs to, if the booking exists and {@code clientEmail} was its client. */
    public Optional<Long> bookingBusinessForClient(long bookingId, String clientEmail) {
        return jdbc.queryForList("SELECT business_id FROM appointments WHERE id = ? AND LOWER(client_email) = LOWER(?)",
                Long.class, bookingId, clientEmail).stream().findFirst();
    }

    public Optional<Long> bookingBusiness(long bookingId) {
        return jdbc.queryForList("SELECT business_id FROM appointments WHERE id = ?", Long.class, bookingId)
                .stream().findFirst();
    }

    public Optional<String> businessName(Long businessId) {
        if (businessId == null) return Optional.empty();
        return jdbc.queryForList("SELECT name FROM businesses WHERE id = ?", String.class, businessId)
                .stream().findFirst();
    }

    // ----- ops queue -----

    public List<SupportTicket> search(String status, String category, String requesterType, String priority,
                                      String assignee, String q) {
        return search(status, category, requesterType, priority, assignee, q, null);
    }

    /** As above, optionally only the tickets raised about one salon (the salon drawer in the admin). */
    public List<SupportTicket> search(String status, String category, String requesterType, String priority,
                                      String assignee, String q, Long businessId) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT " + COLS + " FROM support_tickets t WHERE 1 = 1");
        if (status != null && !status.isBlank()) {
            if ("active".equalsIgnoreCase(status)) {
                sql.append(" AND t.status IN ('NEW','OPEN','WAITING_ON_USER')");
            } else {
                sql.append(" AND t.status = ?");
                args.add(status.toUpperCase());
            }
        }
        if (businessId != null) { sql.append(" AND t.business_id = ?"); args.add(businessId); }
        if (category != null && !category.isBlank()) { sql.append(" AND t.category = ?"); args.add(category.toUpperCase()); }
        if (requesterType != null && !requesterType.isBlank()) { sql.append(" AND t.requester_type = ?"); args.add(requesterType.toUpperCase()); }
        if (priority != null && !priority.isBlank()) { sql.append(" AND t.priority = ?"); args.add(priority.toUpperCase()); }
        if (assignee != null && !assignee.isBlank()) {
            if ("unassigned".equalsIgnoreCase(assignee)) {
                sql.append(" AND t.assignee IS NULL");
            } else {
                sql.append(" AND t.assignee = ?");
                args.add(assignee);
            }
        }
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            sql.append(" AND (LOWER(t.ref) LIKE ? OR LOWER(t.subject) LIKE ? OR LOWER(t.email) LIKE ? OR LOWER(COALESCE(t.name,'')) LIKE ?)");
            args.add(like); args.add(like); args.add(like); args.add(like);
        }
        // A queue, not an archive: people waiting on us first, then the oldest of those.
        sql.append(" ORDER BY CASE t.status WHEN 'NEW' THEN 0 WHEN 'OPEN' THEN 1 WHEN 'WAITING_ON_USER' THEN 2 "
                + "WHEN 'RESOLVED' THEN 3 ELSE 4 END, "
                + "CASE t.priority WHEN 'URGENT' THEN 0 WHEN 'HIGH' THEN 1 WHEN 'NORMAL' THEN 2 ELSE 3 END, "
                + "t.last_message_at ASC LIMIT 300");
        return jdbc.query(sql.toString(), TICKET, args.toArray());
    }

    public Map<String, Long> counts() {
        Map<String, Long> out = new LinkedHashMap<>();
        for (TicketStatus s : TicketStatus.values()) out.put(s.name(), 0L);
        jdbc.query("SELECT status, COUNT(*) AS n FROM support_tickets GROUP BY status",
                rs -> { out.put(rs.getString("status"), rs.getLong("n")); });
        return out;
    }

    public long needingAnswer() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM support_tickets WHERE status = 'NEW' "
                + "OR (status IN ('OPEN','RESOLVED') AND last_author_type = 'USER')", Long.class);
        return n == null ? 0 : n;
    }

    /** Tickets created in [start, end): {created_at, first public admin reply or null}. Real users and salons unless includeTest. */
    public List<Instant[]> firstReplies(Timestamp start, Timestamp end, boolean includeTest) {
        List<Instant[]> out = new ArrayList<>();
        jdbc.query("SELECT t.created_at, (SELECT MIN(m.created_at) FROM support_messages m WHERE m.ticket_id = t.id "
                + "AND m.author_type = 'ADMIN' AND NOT m.internal AND m.created_at >= t.created_at) AS first_reply "
                + "FROM support_tickets t LEFT JOIN users u ON u.id = t.user_id LEFT JOIN businesses b ON b.id = t.business_id "
                + "WHERE t.created_at >= ? AND t.created_at < ? "
                + "AND (? OR (NOT COALESCE(u.is_test, FALSE) AND NOT COALESCE(b.is_test, FALSE))) "
                + "ORDER BY t.created_at DESC LIMIT 5000",
                rs -> {
                    Timestamp c = rs.getTimestamp("created_at");
                    Timestamp f = rs.getTimestamp("first_reply");
                    out.add(new Instant[] {c.toInstant(), f == null ? null : f.toInstant()});
                }, start, end, includeTest);
        return out;
    }

    public long openCount() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM support_tickets WHERE status IN ('NEW','OPEN','WAITING_ON_USER')", Long.class);
        return n == null ? 0 : n;
    }

    public void audit(String actor, String action, String ref, String detail) {
        jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?,?,?,?,?)",
                actor, action, "support_ticket", ref, detail);
    }
}

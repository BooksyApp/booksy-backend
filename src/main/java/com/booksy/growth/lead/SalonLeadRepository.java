package com.booksy.growth.lead;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Plain SQL over {@code salon_leads}, like the other back-office code. */
@Repository
@RequiredArgsConstructor
public class SalonLeadRepository {

    static final String COLS = "id, public_id, salon_name, contact_name, phone, email, address, instagram, preferred_time, "
            + "message, source, locale, status, admin_notes, assigned_to, client_platform, created_at, last_submitted_at, updated_at";

    private static Instant ts(ResultSet rs, String c) throws SQLException {
        Timestamp t = rs.getTimestamp(c);
        return t == null ? null : t.toInstant();
    }

    static final RowMapper<SalonLead> MAP = (rs, n) -> new SalonLead(rs.getLong("id"),
            rs.getObject("public_id", UUID.class), rs.getString("salon_name"), rs.getString("contact_name"),
            rs.getString("phone"), rs.getString("email"), rs.getString("address"), rs.getString("instagram"),
            rs.getString("preferred_time"), rs.getString("message"), rs.getString("source"), rs.getString("locale"),
            rs.getString("status"), rs.getString("admin_notes"), rs.getString("assigned_to"),
            rs.getString("client_platform"), ts(rs, "created_at"), ts(rs, "last_submitted_at"), ts(rs, "updated_at"));

    private final JdbcTemplate jdbc;

    public Optional<SalonLead> findByEmail(String email) {
        return jdbc.query("SELECT " + COLS + " FROM salon_leads WHERE LOWER(email) = LOWER(?)", MAP, email).stream().findFirst();
    }

    public Optional<SalonLead> findByPublicId(UUID id) {
        return jdbc.query("SELECT " + COLS + " FROM salon_leads WHERE public_id = ?", MAP, id).stream().findFirst();
    }

    public SalonLead insert(SalonInterestRequest r, String phone, String locale, String platform, String ipHash) {
        return jdbc.queryForObject("INSERT INTO salon_leads (salon_name, contact_name, phone, email, address, instagram, "
                + "preferred_time, message, source, locale, client_platform, ip_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?,?) RETURNING " + COLS,
                MAP, r.salonName().strip(), r.contactName().strip(), phone, r.email().strip(), r.address().strip(),
                blank(r.instagram()), r.preferredTime(), blank(r.message()), blank(r.source()), locale, platform, ipHash);
    }

    /** A repeat submission: refresh the contact details and message, move last_submitted_at. */
    public void touch(long id, SalonInterestRequest r, String phone, String locale) {
        jdbc.update("UPDATE salon_leads SET salon_name=?, contact_name=?, phone=?, address=?, instagram=COALESCE(?, instagram), "
                + "preferred_time=COALESCE(?, preferred_time), message=COALESCE(?, message), locale=?, "
                + "last_submitted_at=NOW(), updated_at=NOW() WHERE id=?",
                r.salonName().strip(), r.contactName().strip(), phone, r.address().strip(), blank(r.instagram()),
                r.preferredTime(), blank(r.message()), locale, id);
    }

    public List<SalonLead> search(String status, String q, int limit, int offset) {
        List<Object> args = new ArrayList<>();
        String where = where(status, q, args);
        args.add(limit);
        args.add(offset);
        return jdbc.query("SELECT " + COLS + " FROM salon_leads" + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?",
                MAP, args.toArray());
    }

    public long count(String status, String q) {
        List<Object> args = new ArrayList<>();
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM salon_leads" + where(status, q, args), Long.class, args.toArray());
        return n == null ? 0 : n;
    }

    public long countNew() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM salon_leads WHERE status = 'NEW'", Long.class);
        return n == null ? 0 : n;
    }

    private static String where(String status, String q, List<Object> args) {
        StringBuilder w = new StringBuilder(" WHERE 1=1");
        if (status != null && !status.isBlank()) {
            w.append(" AND status = ?");
            args.add(status);
        }
        if (q != null && !q.isBlank()) {
            w.append(" AND (LOWER(salon_name) LIKE ? OR LOWER(email) LIKE ? OR LOWER(contact_name) LIKE ? OR LOWER(COALESCE(instagram,'')) LIKE ?)");
            String like = "%" + q.strip().toLowerCase().replace("%", "").replace("_", "") + "%";
            for (int i = 0; i < 4; i++) args.add(like);
        }
        return w.toString();
    }

    public void update(long id, String status, String adminNotes, boolean notesGiven) {
        jdbc.update("UPDATE salon_leads SET status = COALESCE(?, status), admin_notes = CASE WHEN ? THEN ? ELSE admin_notes END, "
                + "updated_at = NOW() WHERE id = ?", status, notesGiven, adminNotes, id);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}

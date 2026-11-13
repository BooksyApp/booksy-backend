package com.booksy.booking.service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.api.BookingRefs;

/**
 * Published surface of the booking module for the opaque booking identifier
 * ({@code appointments.public_id}). Clients only ever see the UUID; internal code keeps
 * the numeric key. Other modules must use this instead of exposing {@code appointments.id}.
 */
@Service
public class BookingRefsImpl implements BookingRefs {

    private final JdbcTemplate jdbc;

    public BookingRefsImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Resolve a client-supplied UUID string to the internal id; anything else is a 404. */
    @Override
    public long resolve(String ref) {
        UUID uuid = parse(ref);
        List<Long> ids = jdbc.queryForList("SELECT id FROM appointments WHERE public_id = ?", Long.class, uuid);
        if (ids.isEmpty()) throw notFound();
        return ids.get(0);
    }

    /** Like {@link #resolve} but a null/blank ref yields null. */
    @Override
    public Long resolveOrNull(String ref) {
        return ref == null || ref.isBlank() ? null : resolve(ref.trim());
    }

    @Override
    public UUID publicIdOf(long id) {
        List<UUID> r = jdbc.queryForList("SELECT public_id FROM appointments WHERE id = ?", UUID.class, id);
        return r.isEmpty() ? null : r.get(0);
    }

    @Override
    public Map<Long, UUID> publicIdsOf(Collection<Long> ids) {
        Map<Long, UUID> out = new HashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        List<Long> distinct = ids.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) return out;
        String in = String.join(",", java.util.Collections.nCopies(distinct.size(), "?"));
        jdbc.query("SELECT id, public_id FROM appointments WHERE id IN (" + in + ")",
                rs -> { out.put(rs.getLong(1), rs.getObject(2, UUID.class)); },
                distinct.toArray());
        return out;
    }

    static UUID parse(String ref) {
        if (ref == null) throw notFound();
        try {
            return UUID.fromString(ref.trim());
        } catch (IllegalArgumentException e) {
            throw notFound();
        }
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found");
    }
}

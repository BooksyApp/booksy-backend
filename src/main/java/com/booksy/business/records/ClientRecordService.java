package com.booksy.business.records;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;
import com.booksy.platform.storage.PrivateUploads;

/**
 * What the salon knows about a client, kept between visits.
 *
 * <p>{@code clients.notes} has been one TEXT box since the first migration, which is
 * where a colour formula goes to be overwritten by whoever types in it next. A formula, an
 * allergy and "she likes it shorter than she says" have three different lifetimes and one
 * of them is a safety matter, so they are three kinds of note rather than one paragraph.
 */
@Service
public class ClientRecordService {

    private final JdbcTemplate jdbc;

    private final ImageStorage storage;
    private final PrivateUploads privateUploads;

    public ClientRecordService(JdbcTemplate jdbc, ImageStorage storage, PrivateUploads privateUploads) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.privateUploads = privateUploads;
    }

    /** Everything a stylist should see before this client sits down. */
    public Map<String, Object> record(long businessId, long clientId) {
        assertOwned(businessId, clientId);
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("notes", jdbc.queryForList(
                "SELECT id, kind, body, pinned, (SELECT ap.public_id FROM appointments ap WHERE ap.id = client_notes.appointment_id) AS appointment_id, author_name, created_at, updated_at "
                + "FROM client_notes WHERE client_id = ? "
                // Allergies first whatever else is pinned: it is the one that matters
                // before anybody touches anything.
                + "ORDER BY (kind = 'ALLERGY') DESC, pinned DESC, created_at DESC LIMIT 200", clientId));

        out.put("photos", signed(jdbc.queryForList(
                "SELECT id, url, kind, caption, taken_on, (SELECT ap.public_id FROM appointments ap WHERE ap.id = client_photos.appointment_id) AS appointment_id FROM client_photos "
                + "WHERE client_id = ? ORDER BY taken_on DESC, id DESC LIMIT 100", clientId)));

        out.put("visits", jdbc.queryForList(
                "SELECT a.public_id AS id, a.appointment_date, a.start_time, a.service_name, a.price, a.status, "
                + "s.name AS staff_name FROM appointments a LEFT JOIN staff s ON s.id = a.staff_id "
                + "WHERE a.business_id = ? AND a.client_id = ? "
                + "ORDER BY a.appointment_date DESC LIMIT 50", businessId, clientId));

        return out;
    }

    /** The row's numeric appointment_id never leaves the API: swap it for the booking's public UUID. */
    private Map<String, Object> withPublicAppointment(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>(row);
        Object apptId = out.get("appointment_id");
        if (apptId instanceof Number n) {
            List<java.util.UUID> ids = jdbc.queryForList(
                    "SELECT public_id FROM appointments WHERE id = ?", java.util.UUID.class, n.longValue());
            out.put("appointment_id", ids.isEmpty() ? null : ids.get(0));
        }
        return out;
    }

    /** The few a stylist needs at the chair: allergies and anything pinned. */
    public List<Map<String, Object>> alerts(long businessId, long clientId) {
        return jdbc.queryForList(
                "SELECT id, kind, body FROM client_notes WHERE business_id = ? AND client_id = ? "
                + "AND (kind = 'ALLERGY' OR pinned) ORDER BY (kind = 'ALLERGY') DESC, created_at DESC LIMIT 10",
                businessId, clientId);
    }

    @Transactional
    public Map<String, Object> addNote(long businessId, long clientId, String kind, String body,
                                       boolean pinned, Long appointmentId, Long authorId, String authorName) {
        assertOwned(businessId, clientId);
        if (body == null || body.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A note needs something in it");
        }
        String type = kind != null && !kind.isBlank() ? kind.toUpperCase() : "NOTE";
        if (!List.of("NOTE", "FORMULA", "ALLERGY", "PREFERENCE", "VISIT").contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown note kind: " + kind);
        }
        // An allergy is always pinned. Nobody should be able to file one where it will not
        // be seen.
        boolean stick = pinned || "ALLERGY".equals(type);

        Long id = jdbc.queryForObject(
                "INSERT INTO client_notes (business_id, client_id, kind, body, pinned, appointment_id, "
                + "author_id, author_name) VALUES (?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, businessId, clientId, type, body.trim(), stick, appointmentId, authorId, authorName);
        return withPublicAppointment(jdbc.queryForMap("SELECT * FROM client_notes WHERE id = ?", id));
    }

    @Transactional
    public Map<String, Object> updateNote(long businessId, long noteId, String body, Boolean pinned) {
        int rows = jdbc.update(
                "UPDATE client_notes SET body = COALESCE(?, body), pinned = COALESCE(?, pinned), "
                + "updated_at = NOW() WHERE id = ? AND business_id = ?",
                body, pinned, noteId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such note");
        }
        return jdbc.queryForMap("SELECT * FROM client_notes WHERE id = ?", noteId);
    }

    @Transactional
    public void deleteNote(long businessId, long noteId) {
        int rows = jdbc.update("DELETE FROM client_notes WHERE id = ? AND business_id = ?", noteId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such note");
        }
    }

    // ----- photos -----

    @Transactional
    public Map<String, Object> addPhoto(long businessId, long clientId, String url, String kind,
                                        String caption, Long appointmentId) {
        assertOwned(businessId, clientId);
        if (url == null || url.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A photo needs a link");
        }
        java.util.UUID upload = ImageStorage.uploadIdOf(url.trim());
        if (upload != null) {
            // W1-09: a photo another salon already holds cannot be claimed here to get a signed link to it.
            Integer foreign = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM client_photos WHERE url LIKE ? AND business_id <> ?", Integer.class,
                    ImageStorage.URL_PREFIX + upload + "%", businessId);
            if (foreign != null && foreign > 0) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "That photo belongs to another salon");
            }
        }
        String type = "BEFORE".equalsIgnoreCase(kind) ? "BEFORE" : "AFTER";
        Long id = jdbc.queryForObject(
                "INSERT INTO client_photos (business_id, client_id, appointment_id, url, kind, caption) "
                + "VALUES (?,?,?,?,?,?) RETURNING id",
                Long.class, businessId, clientId, appointmentId, url.trim(), type, caption);
        return signed(withPublicAppointment(jdbc.queryForMap("SELECT * FROM client_photos WHERE id = ?", id)));
    }

    /**
     * W1-09: the row goes and so does the file — a deleted before/after photo must not stay on
     * disk behind a URL. The file is removed only when no other photo row still points at it.
     */
    @Transactional
    public void deletePhoto(long businessId, long photoId) {
        List<String> urls = jdbc.queryForList(
                "SELECT url FROM client_photos WHERE id = ? AND business_id = ?", String.class, photoId, businessId);
        int rows = jdbc.update("DELETE FROM client_photos WHERE id = ? AND business_id = ?", photoId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such photo");
        }
        java.util.UUID upload = urls.isEmpty() ? null : ImageStorage.uploadIdOf(urls.get(0));
        if (upload != null) {
            Integer still = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM client_photos WHERE url LIKE ?", Integer.class,
                    ImageStorage.URL_PREFIX + upload + "%");
            if (still == null || still == 0) storage.delete(upload);
        }
    }

    /** W1-09: client photos leave with a short-lived signed URL, never the bare upload URL. */
    private List<Map<String, Object>> signed(List<Map<String, Object>> rows) {
        return rows.stream().map(this::signed).toList();
    }

    private Map<String, Object> signed(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>(row);
        if (out.get("url") instanceof String u) out.put("url", privateUploads.sign(u));
        return out;
    }

    private void assertOwned(long businessId, long clientId) {
        Integer owned = jdbc.queryForObject(
                "SELECT COUNT(*) FROM clients WHERE id = ? AND business_id = ?",
                Integer.class, clientId, businessId);
        if (owned == null || owned == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such client");
        }
    }
}

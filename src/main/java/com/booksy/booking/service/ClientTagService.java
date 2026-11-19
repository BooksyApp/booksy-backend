package com.booksy.booking.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W2-05 / FG-W2-06: the salon's own marks on a client. Tags are coloured and can be put on
 * several clients; a block records a reason and stops online booking at this salon only.
 * Everything here is scoped to one business, so one salon never sees another's tags.
 */
@Service
public class ClientTagService {

    private static final Pattern COLOUR = Pattern.compile("#[0-9A-Fa-f]{6}");

    private final JdbcTemplate jdbc;

    public ClientTagService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> tags(long businessId) {
        return jdbc.queryForList(
                "SELECT public_id AS id, name, colour FROM client_tags WHERE business_id = ? ORDER BY LOWER(name)",
                businessId);
    }

    @Transactional
    public Map<String, Object> createTag(long businessId, String name, String colour) {
        String tagName = name == null ? "" : name.trim();
        if (tagName.isEmpty() || tagName.length() > 40) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A tag needs a name of 1 to 40 characters");
        }
        String tagColour = colour == null ? "" : colour.trim();
        if (!COLOUR.matcher(tagColour).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Colour must look like #RRGGBB");
        }
        try {
            UUID id = jdbc.queryForObject(
                    "INSERT INTO client_tags (business_id, name, colour) VALUES (?,?,?) RETURNING public_id",
                    UUID.class, businessId, tagName, tagColour);
            return Map.of("id", id, "name", tagName, "colour", tagColour);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tag with this name already exists");
        }
    }

    /** Rename and/or recolour a tag (the clients that carry it keep it). */
    @Transactional
    public Map<String, Object> updateTag(long businessId, long tagId, String name, String colour) {
        String tagName = name == null ? "" : name.trim();
        if (tagName.isEmpty() || tagName.length() > 40) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A tag needs a name of 1 to 40 characters");
        }
        String tagColour = colour == null ? "" : colour.trim();
        if (!COLOUR.matcher(tagColour).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Colour must look like #RRGGBB");
        }
        try {
            List<UUID> id = jdbc.queryForList(
                    "UPDATE client_tags SET name = ?, colour = ? WHERE id = ? AND business_id = ? RETURNING public_id",
                    UUID.class, tagName, tagColour, tagId, businessId);
            if (id.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such tag");
            }
            return Map.of("id", id.get(0), "name", tagName, "colour", tagColour);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A tag with this name already exists");
        }
    }

    @Transactional
    public void deleteTag(long businessId, long tagId) {
        int rows = jdbc.update("DELETE FROM client_tags WHERE id = ? AND business_id = ?", tagId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such tag");
        }
    }

    /** The tags on one client, plus the salon's block on that client. */
    public Map<String, Object> crm(long businessId, long clientId) {
        assertOwned(businessId, clientId);
        Map<String, Object> block = jdbc.queryForMap(
                "SELECT (blocked_at IS NOT NULL) AS blocked, block_reason AS \"blockReason\" FROM clients WHERE id = ?",
                clientId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tags", jdbc.queryForList(
                "SELECT t.public_id AS id, t.name, t.colour FROM client_tag_links l "
                + "JOIN client_tags t ON t.id = l.tag_id WHERE l.client_id = ? ORDER BY LOWER(t.name)", clientId));
        out.put("blocked", block.get("blocked"));
        out.put("blockReason", block.get("blockReason"));
        return out;
    }

    /** Replaces the client's tags with exactly these (public ids of this salon's tags). */
    @Transactional
    public Map<String, Object> setTags(long businessId, long clientId, List<String> tagIds) {
        assertOwned(businessId, clientId);
        List<Long> internal = new ArrayList<>();
        for (String raw : tagIds == null ? List.<String>of() : tagIds) {
            Long id = tagIdOf(businessId, raw);
            if (!internal.contains(id)) internal.add(id);
        }
        jdbc.update("DELETE FROM client_tag_links WHERE client_id = ?", clientId);
        for (Long tagId : internal) {
            jdbc.update("INSERT INTO client_tag_links (client_id, tag_id) VALUES (?, ?)", clientId, tagId);
        }
        return crm(businessId, clientId);
    }

    @Transactional
    public Map<String, Object> block(long businessId, long clientId, String reason) {
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty() || why.length() > 500) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A block needs a reason of up to 500 characters");
        }
        updateBlock(businessId, clientId,
                "UPDATE clients SET blocked_at = NOW(), block_reason = ?, updated_at = NOW() WHERE id = ? AND business_id = ?",
                why);
        return crm(businessId, clientId);
    }

    @Transactional
    public Map<String, Object> unblock(long businessId, long clientId) {
        updateBlock(businessId, clientId,
                "UPDATE clients SET blocked_at = NULL, block_reason = NULL, updated_at = NOW() WHERE id = ? AND business_id = ?",
                null);
        return crm(businessId, clientId);
    }

    private void updateBlock(long businessId, long clientId, String sql, String reason) {
        int rows = reason == null
                ? jdbc.update(sql, clientId, businessId)
                : jdbc.update(sql, reason, clientId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such client");
        }
    }

    private Long tagIdOf(long businessId, String raw) {
        UUID publicId;
        try {
            publicId = UUID.fromString(raw);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown tag: " + raw);
        }
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM client_tags WHERE business_id = ? AND public_id = ?", Long.class, businessId, publicId);
        if (ids.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown tag: " + raw);
        }
        return ids.get(0);
    }

    private void assertOwned(long businessId, long clientId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM clients WHERE id = ? AND business_id = ?", Integer.class, clientId, businessId);
        if (n == null || n == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such client");
        }
    }
}

package com.booksy.business.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.business.api.SalonSlugs;

/**
 * business.getbooqi.tech/&lt;slug&gt;_&lt;publicId&gt;/… → the salon, for its owner or an active
 * team member only. Anybody else — another salon's owner, a customer, an unknown or
 * malformed key — gets the same empty answer (404), so the panel never confirms that a
 * salon exists to someone who does not work there. The slug is cosmetic: the salon is
 * found by its UUID and the canonical key is returned for the client to redirect to.
 */
@Service
public class PanelSalonResolver {

    private final JdbcTemplate jdbc;

    public PanelSalonResolver(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Map<String, Object>> resolve(long userId, String key) {
        Optional<UUID> publicId = SalonSlugs.panelPublicId(key);
        if (publicId.isEmpty()) return Optional.empty();
        return jdbc.query(
                "SELECT b.id, b.name, b.public_id FROM businesses b WHERE b.public_id = ? AND (b.owner_id = ? "
                        + "OR EXISTS (SELECT 1 FROM staff s WHERE s.business_id = b.id AND s.user_id = ? AND s.is_active = TRUE))",
                rs -> {
                    if (!rs.next()) return Optional.<Map<String, Object>>empty();
                    UUID id = rs.getObject("public_id", UUID.class);
                    String canonical = SalonSlugs.panelKey(rs.getString("name"), id);
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("id", rs.getLong("id"));
                    out.put("publicId", id);
                    out.put("name", rs.getString("name"));
                    out.put("panelKey", canonical);
                    out.put("canonical", canonical.equals(key.trim()));
                    return Optional.of(out);
                },
                publicId.get(), userId, userId);
    }
}

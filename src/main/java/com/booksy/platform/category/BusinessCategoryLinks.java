package com.booksy.platform.category;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * A salon's categories (V442): the ordered list in business_category_links, first = primary.
 * businesses.category keeps the primary category's name for installed apps. Shared kernel, so
 * the business module and assisted-salon creation write categories through the same path.
 */
public final class BusinessCategoryLinks {

    public static final int MAX = 5;

    /** A catalog category: the slug is what links and APIs carry, the name what businesses.category holds. */
    public record Cat(String slug, String name) {}

    private BusinessCategoryLinks() {}

    /**
     * Resolves what the client sent (slugs or names, any case) to active catalog categories, in
     * order and de-duplicated. 400 with an Azerbaijani message when none, too many, or unknown.
     */
    public static List<Cat> resolve(JdbcTemplate jdbc, List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            throw bad("Ən azı bir kateqoriya seçilməlidir");
        }
        if (raw.size() > MAX * 4) {
            throw bad("Ən çox " + MAX + " kateqoriya seçmək olar");
        }
        Map<String, Cat> out = new LinkedHashMap<>();
        for (String r : raw) {
            if (r == null || r.isBlank()) {
                throw bad("Kateqoriya boş ola bilməz");
            }
            String t = r.trim();
            List<Map<String, Object>> hit = jdbc.queryForList(
                    "SELECT slug, name FROM business_categories "
                            + "WHERE active AND (lower(name) = lower(?) OR slug = lower(?)) LIMIT 1", t, t);
            if (hit == null || hit.isEmpty()) {
                throw bad("Naməlum və ya aktiv olmayan kateqoriya: " + t);
            }
            Cat c = new Cat(String.valueOf(hit.get(0).get("slug")), String.valueOf(hit.get(0).get("name")));
            out.putIfAbsent(c.slug(), c);
        }
        if (out.size() > MAX) {
            throw bad("Ən çox " + MAX + " kateqoriya seçmək olar");
        }
        return new ArrayList<>(out.values());
    }

    /** Replaces the salon's links with these categories; position 0 is the primary. */
    public static void replace(JdbcTemplate jdbc, long businessId, List<Cat> cats) {
        jdbc.update("DELETE FROM business_category_links WHERE business_id = ?", businessId);
        int pos = 0;
        for (Cat c : cats) {
            jdbc.update("INSERT INTO business_category_links (business_id, category_slug, position) VALUES (?, ?, ?)",
                    businessId, c.slug(), pos++);
        }
    }

    /**
     * Single primary link from a catalog name, for callers that already hold a known-good name
     * (assisted-salon packs). A name missing from the catalog adds no link.
     */
    public static void linkPrimaryByName(JdbcTemplate jdbc, long businessId, String name) {
        jdbc.update("DELETE FROM business_category_links WHERE business_id = ?", businessId);
        jdbc.update("INSERT INTO business_category_links (business_id, category_slug, position) "
                + "SELECT ?, slug, 0 FROM business_categories WHERE lower(name) = lower(?) OR slug = lower(?) "
                + "ORDER BY id LIMIT 1", businessId, name, name);
    }

    /** Slugs per salon, primary first. Salons without links are absent from the map. */
    public static Map<Long, List<String>> slugsFor(JdbcTemplate jdbc, Collection<Long> businessIds) {
        Map<Long, List<String>> out = new HashMap<>();
        if (businessIds == null || businessIds.isEmpty()) return out;
        String in = String.join(",", java.util.Collections.nCopies(businessIds.size(), "?"));
        jdbc.query("SELECT business_id, category_slug FROM business_category_links WHERE business_id IN (" + in
                        + ") ORDER BY business_id, position",
                rs -> {
                    out.computeIfAbsent(rs.getLong("business_id"), k -> new ArrayList<>())
                            .add(rs.getString("category_slug"));
                },
                businessIds.toArray());
        return out;
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }
}

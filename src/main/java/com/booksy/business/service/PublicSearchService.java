package com.booksy.business.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;

import com.booksy.business.api.SalonSlugs;

/**
 * The search panel's two lookups (founder-approved 2026-11-17, artifacts/search-panel):
 * "NƏ" suggestions while typing, and "HARADA" — the cities that actually have a listed salon.
 * Both use {@link PublicStudioService#LISTED_SALON}, so nothing is offered that the directory
 * would then hide. Ids leave as public UUIDs / slugs only.
 */
@Service
public class PublicSearchService {

    static final int MIN_QUERY = 2;
    static final int MAX_QUERY = 60;
    static final int MAX_LIMIT = 10;

    private final JdbcTemplate jdbc;
    private final SalonSlugs slugs;

    /** Keystrokes repeat; a short cache keeps the database out of it. */
    private final Cache<String, Map<String, Object>> suggestCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60))
            .maximumSize(5_000)
            .build();

    /** The city list changes when a salon opens/closes — 5 minutes is fresh enough. */
    private final Cache<String, List<Map<String, Object>>> citiesCache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(5))
            .maximumSize(50)
            .build();

    public PublicSearchService(JdbcTemplate jdbc, @Nullable SalonSlugs slugs) {
        this.jdbc = jdbc;
        this.slugs = slugs;
    }

    /** Services (by name, with how many listed salons offer them) and salons matching {@code q}. */
    public Map<String, Object> suggest(String q, @Nullable String country, int limit) {
        String text = q == null ? "" : q.trim();
        if (text.length() > MAX_QUERY) text = text.substring(0, MAX_QUERY);
        int n = Math.max(1, Math.min(limit, MAX_LIMIT));
        String cc = normalizeCountry(country);
        Map<String, Object> empty = new LinkedHashMap<>();
        empty.put("q", text);
        empty.put("services", List.of());
        empty.put("salons", List.of());
        if (text.length() < MIN_QUERY) return empty;
        String key = (cc == null ? "*" : cc) + "|" + n + "|" + text.toLowerCase();
        String finalText = text;
        return suggestCache.get(key, k -> load(finalText, cc, n));
    }

    private Map<String, Object> load(String text, @Nullable String cc, int n) {
        String like = "%" + escapeLike(text.toLowerCase()) + "%";
        String prefix = escapeLike(text.toLowerCase()) + "%";
        String countrySql = cc == null ? "" : " AND b.country_code = ?";

        List<Object> sArgs = new ArrayList<>(List.of(like));
        if (cc != null) sArgs.add(cc);
        sArgs.add(prefix);
        sArgs.add(n);
        List<Map<String, Object>> services = new ArrayList<>();
        jdbc.query("SELECT min(s.name) AS name, count(DISTINCT b.id) AS salons FROM services s "
                        + "JOIN businesses b ON b.id = s.business_id "
                        + "WHERE " + PublicStudioService.LISTED_SALON
                        + " AND COALESCE(s.is_active, TRUE) AND COALESCE(s.is_visible, TRUE)"
                        + " AND lower(s.name) LIKE ? ESCAPE '\\'" + countrySql
                        + " GROUP BY lower(s.name)"
                        + " ORDER BY bool_or(lower(s.name) LIKE ? ESCAPE '\\') DESC, count(DISTINCT b.id) DESC, min(s.name)"
                        + " LIMIT ?",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", rs.getString("name"));
                    m.put("salonCount", rs.getInt("salons"));
                    services.add(m);
                }, sArgs.toArray());

        List<Object> bArgs = new ArrayList<>(List.of(like));
        if (cc != null) bArgs.add(cc);
        bArgs.add(prefix);
        bArgs.add(n);
        List<long[]> internal = new ArrayList<>();
        List<Map<String, Object>> salons = new ArrayList<>();
        jdbc.query("SELECT b.id, b.public_id, b.name, b.city, b.cover_image_url FROM businesses b"
                        + " WHERE " + PublicStudioService.LISTED_SALON
                        + " AND lower(b.name) LIKE ? ESCAPE '\\'" + countrySql
                        + " ORDER BY (lower(b.name) LIKE ? ESCAPE '\\') DESC, b.is_promoted DESC, b.name LIMIT ?",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", String.valueOf(rs.getObject("public_id")));
                    m.put("slug", null);
                    m.put("name", rs.getString("name"));
                    m.put("city", rs.getString("city"));
                    m.put("coverImageUrl", rs.getString("cover_image_url"));
                    salons.add(m);
                    internal.add(new long[] {rs.getLong("id")});
                }, bArgs.toArray());
        if (slugs != null && !internal.isEmpty()) {
            Map<Long, String> bySlug = slugs.slugsFor(internal.stream().map(a -> a[0]).toList());
            for (int i = 0; i < salons.size(); i++) salons.get(i).put("slug", bySlug.get(internal.get(i)[0]));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("q", text);
        out.put("services", services);
        out.put("salons", salons);
        return out;
    }

    /** Cities with at least one listed salon, busiest first; districts where known (P2 data). */
    public List<Map<String, Object>> cities(@Nullable String country) {
        String cc = normalizeCountry(country);
        return citiesCache.get(cc == null ? "*" : cc, k -> loadCities(cc));
    }

    private List<Map<String, Object>> loadCities(@Nullable String cc) {
        String countrySql = cc == null ? "" : " AND b.country_code = ?";
        Object[] args = cc == null ? new Object[0] : new Object[] {cc};
        Map<String, Map<String, Object>> byCity = new LinkedHashMap<>();
        jdbc.query("SELECT min(b.city) AS city, count(*) AS salons FROM businesses b"
                        + " WHERE " + PublicStudioService.LISTED_SALON + " AND b.city IS NOT NULL" + countrySql
                        + " GROUP BY lower(b.city) ORDER BY count(*) DESC, min(b.city)",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("city", rs.getString("city"));
                    m.put("salonCount", rs.getInt("salons"));
                    m.put("districts", new ArrayList<Map<String, Object>>());
                    byCity.put(rs.getString("city").toLowerCase(), m);
                }, args);
        jdbc.query("SELECT lower(b.city) AS city_key, min(b.district) AS district, count(*) AS salons FROM businesses b"
                        + " WHERE " + PublicStudioService.LISTED_SALON
                        + " AND b.city IS NOT NULL AND b.district IS NOT NULL AND b.district <> ''" + countrySql
                        + " GROUP BY lower(b.city), lower(b.district) ORDER BY count(*) DESC, min(b.district)",
                rs -> {
                    Map<String, Object> city = byCity.get(rs.getString("city_key"));
                    if (city == null) return;
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> d = (List<Map<String, Object>>) city.get("districts");
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", rs.getString("district"));
                    m.put("salonCount", rs.getInt("salons"));
                    d.add(m);
                }, args);
        return List.copyOf(byCity.values());
    }

    @Nullable static String normalizeCountry(@Nullable String country) {
        return country != null && country.trim().matches("(?i)[a-z]{2}") ? country.trim().toUpperCase() : null;
    }

    /** LIKE wildcards in user text are literal characters, not patterns. */
    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}

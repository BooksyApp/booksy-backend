package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Turning a feature on for some people before turning it on for everyone.
 *
 * {@code platform_settings} is one value per key, so every rollout was all-or-nothing:
 * ship to all 248 salons at once, or do not ship. A flag here resolves most-specific
 * first — this business, then its country, then the global default, then off — which
 * means widening a rollout is a row, not a release.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class FeatureFlagService {

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;

    /** Every flag with its global default and each override, for the back office. */
    public List<Map<String, Object>> all() {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT f.*, "
                + "CASE WHEN f.scope_type = 'business' "
                + "     THEN (SELECT b.name FROM businesses b WHERE b.id::text = f.scope_id) "
                + "     WHEN f.scope_type = 'country' "
                + "     THEN (SELECT c.name FROM supported_countries c WHERE c.code = f.scope_id) "
                + "     END AS scope_name "
                + ", (SELECT b.public_id::text FROM businesses b WHERE f.scope_type = 'business' "
                + "    AND b.id::text = f.scope_id) AS scope_business_ref "
                + "FROM feature_flags f ORDER BY f.flag_key, f.scope_type DESC, f.scope_id");
        // UUID phase 2: a salon-scoped override names the salon by its public id, never the number.
        for (Map<String, Object> r : rows) {
            Object ref = r.remove("scope_business_ref");
            if ("business".equals(r.get("scope_type"))) r.put("scope_id", ref);
        }
        return rows;
    }

    /**
     * What is on for one salon, after the overrides are applied.
     *
     * This is the answer the clients get, and the one support needs when a salon says a
     * feature is missing: it says which rule decided, not just true or false.
     */
    public Map<String, Object> resolveFor(Long businessId) {
        String countryCode = null;
        if (businessId != null) {
            try {
                countryCode = jdbc.queryForObject(
                        "SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
            } catch (Exception ignored) {
                // No such business, or no country on it: the global defaults still apply.
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList("SELECT DISTINCT flag_key FROM feature_flags")) {
            String key = String.valueOf(row.get("flag_key"));
            out.put(key, resolveOne(key, businessId, countryCode));
        }
        return out;
    }

    /** One flag for one salon, after the overrides (for paid-plan gates such as white_label). */
    public boolean isEnabled(String key, long businessId) {
        String countryCode = null;
        try {
            countryCode = jdbc.queryForObject("SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
        } catch (Exception ignored) {
            // no country: the global default still applies
        }
        return Boolean.TRUE.equals(resolveOne(key, businessId, countryCode).get("enabled"));
    }

    /** One flag resolved for a salon (or the global default when businessId is null), with decidedBy. */
    public Map<String, Object> resolve(String key, Long businessId) {
        String countryCode = null;
        if (businessId != null) {
            try {
                countryCode = jdbc.queryForObject("SELECT country_code FROM businesses WHERE id = ?", String.class, businessId);
            } catch (Exception ignored) {
                // no such salon or no country: the global default still applies
            }
        }
        return resolveOne(key, businessId, countryCode);
    }

    private Map<String, Object> resolveOne(String key, Long businessId, String countryCode) {
        Map<String, Object> answer = new LinkedHashMap<>();
        // Most specific first. The first row that exists wins, which is what makes a
        // per-salon override able to contradict its country.
        if (businessId != null) {
            Boolean business = flagValue(key, "business", String.valueOf(businessId));
            if (business != null) {
                answer.put("enabled", business);
                answer.put("decidedBy", "business");
                return answer;
            }
        }
        if (countryCode != null) {
            Boolean country = flagValue(key, "country", countryCode);
            if (country != null) {
                answer.put("enabled", country);
                answer.put("decidedBy", "country");
                return answer;
            }
        }
        Boolean global = flagValue(key, "global", "*");
        answer.put("enabled", Boolean.TRUE.equals(global));
        answer.put("decidedBy", global == null ? "default" : "global");
        return answer;
    }

    private Boolean flagValue(String key, String scopeType, String scopeId) {
        try {
            List<Boolean> found = jdbc.queryForList(
                    "SELECT enabled FROM feature_flags WHERE flag_key = ? AND scope_type = ? AND scope_id = ?",
                    Boolean.class, key, scopeType, scopeId);
            return found.isEmpty() ? null : found.get(0);
        } catch (Exception e) {
            log.warn("Could not read flag {} for {} {}: {}", key, scopeType, scopeId, e.toString());
            return null;
        }
    }

    /** Set a flag, globally or for one country or salon. */
    @Transactional
    public void set(String actor, String key, String scopeType, String scopeId, boolean enabled, String description) {
        if (key == null || key.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A flag needs a key");
        }
        String scope = scopeType == null || scopeType.isBlank() ? "global" : scopeType.toLowerCase();
        if (!List.of("global", "country", "business").contains(scope)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Scope is global, country or business");
        }
        String id = "global".equals(scope) ? "*" : (scopeId == null ? "" : scopeId.trim());
        if ("business".equals(scope) && com.booksy.platform.ids.api.IdRef.isCanonicalUuid(id)) {
            // The admin sends the salon's public id; the flag row keeps the internal one.
            List<Long> internal = jdbc.queryForList(
                    "SELECT id FROM businesses WHERE public_id = ?::uuid", Long.class, id);
            if (internal.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such salon");
            id = String.valueOf(internal.get(0));
        }
        if (!"global".equals(scope) && id.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say which country or salon");
        }
        jdbc.update(
                "INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled, description, updated_by) "
                + "VALUES (?, ?, ?, ?, ?, ?) "
                + "ON CONFLICT (flag_key, scope_type, scope_id) DO UPDATE SET enabled = EXCLUDED.enabled, "
                + "description = COALESCE(EXCLUDED.description, feature_flags.description), "
                + "updated_by = EXCLUDED.updated_by, updated_at = now()",
                key.trim(), scope, id, enabled, description, actor);
        admin.audit(actor, enabled ? "flag.on" : "flag.off", "flag",
                key.trim(), scope + ":" + id);
    }

    /**
     * Removing an override, which is not the same as turning a flag off.
     *
     * A salon with the override deleted goes back to whatever its country or the global
     * default says; a salon with it set to false stays off however the rollout widens.
     */
    @Transactional
    public void remove(String actor, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT * FROM feature_flags WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such flag");
        Map<String, Object> row = rows.get(0);
        if ("global".equals(String.valueOf(row.get("scope_type")))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A global default cannot be removed, only turned off — deleting it would leave the "
                    + "flag with no answer at all.");
        }
        jdbc.update("DELETE FROM feature_flags WHERE id = ?", id);
        admin.audit(actor, "flag.override_removed", "flag", String.valueOf(row.get("flag_key")),
                row.get("scope_type") + ":" + row.get("scope_id"));
    }
}

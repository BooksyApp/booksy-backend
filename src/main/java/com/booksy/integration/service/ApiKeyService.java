package com.booksy.integration.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Array;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.security.ApiKeyAuthFilter;
import com.booksy.platform.security.ApiKeyAuthenticator;
import com.booksy.platform.security.ApiKeyPrincipal;

/**
 * FG-W5-11: the salon's API keys. The key is shown once, when it is made; only its SHA-256 is stored
 * (the key is 256 random bits, so a fast hash is enough: there is nothing to brute-force).
 */
@Service
@RequiredArgsConstructor
public class ApiKeyService implements ApiKeyAuthenticator {

    static final int MAX_ACTIVE_KEYS = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final com.booksy.platform.settings.IntegrationSwitches switches;

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String newKey() {
        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        return ApiKeyAuthFilter.KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public List<Map<String, Object>> list(long businessId) {
        return jdbc.query("SELECT id, name, key_prefix, scopes, created_at, last_used_at, revoked_at "
                + "FROM api_keys WHERE business_id = ? ORDER BY created_at DESC", (rs, n) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", rs.getObject("id", UUID.class));
            m.put("name", rs.getString("name"));
            m.put("prefix", rs.getString("key_prefix"));
            m.put("scopes", textArray(rs.getArray("scopes")));
            m.put("createdAt", rs.getObject("created_at", java.time.OffsetDateTime.class));
            m.put("lastUsedAt", rs.getObject("last_used_at", java.time.OffsetDateTime.class));
            m.put("revokedAt", rs.getObject("revoked_at", java.time.OffsetDateTime.class));
            return m;
        }, businessId);
    }

    /** Makes a key. The returned map is the only place the secret ever appears. */
    public Map<String, Object> create(long businessId, String name, List<String> scopes, Long userId) {
        if (!switches.enabled("api_keys")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "API keys are switched off by booqi for now");
        }
        String clean = name == null ? "" : name.trim();
        if (clean.isEmpty() || clean.length() > 120) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Give the key a name (max 120 characters)");
        }
        Set<String> valid = ApiScopes.validate(scopes);
        Integer active = jdbc.queryForObject(
                "SELECT COUNT(*) FROM api_keys WHERE business_id = ? AND revoked_at IS NULL", Integer.class, businessId);
        if (active != null && active >= MAX_ACTIVE_KEYS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "At most " + MAX_ACTIVE_KEYS + " active keys; revoke one first");
        }
        String key = newKey();
        UUID id = jdbc.queryForObject(
                "INSERT INTO api_keys (business_id, name, key_prefix, key_hash, scopes, created_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?) RETURNING id",
                UUID.class, businessId, clean, key.substring(0, 12), sha256(key), valid.toArray(new String[0]), userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("name", clean);
        out.put("prefix", key.substring(0, 12));
        out.put("scopes", List.copyOf(valid));
        out.put("key", key);
        return out;
    }

    /** Revokes one of this salon's keys; a key of another salon is "not found". */
    public void revoke(long businessId, UUID keyId) {
        int n = jdbc.update("UPDATE api_keys SET revoked_at = NOW() WHERE id = ? AND business_id = ? AND revoked_at IS NULL",
                keyId, businessId);
        if (n == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Key not found");
    }

    @Override
    public Optional<ApiKeyPrincipal> authenticate(String rawKey) {
        if (rawKey == null || !rawKey.startsWith(ApiKeyAuthFilter.KEY_PREFIX) || rawKey.length() > 100
                || !switches.enabled("api_keys")) {
            return Optional.empty();
        }
        List<ApiKeyPrincipal> found = jdbc.query(
                "SELECT id, business_id, scopes FROM api_keys WHERE key_hash = ? AND revoked_at IS NULL",
                (rs, n) -> new ApiKeyPrincipal(rs.getObject("id", UUID.class), rs.getLong("business_id"),
                        Set.copyOf(textArray(rs.getArray("scopes")))),
                sha256(rawKey));
        if (found.isEmpty()) return Optional.empty();
        ApiKeyPrincipal p = found.get(0);
        // Not on every call: once every few minutes is enough to see whether a key is still in use.
        jdbc.update("UPDATE api_keys SET last_used_at = NOW() WHERE id = ? "
                + "AND (last_used_at IS NULL OR last_used_at < NOW() - INTERVAL '5 minutes')", p.keyId());
        return Optional.of(p);
    }

    static List<String> textArray(Array a) throws java.sql.SQLException {
        if (a == null) return List.of();
        return List.of((String[]) a.getArray());
    }
}

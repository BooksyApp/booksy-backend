package com.booksy.auth.service;

import java.math.BigInteger;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Fetches Google's / Apple's published RSA keys and keeps them for an hour. An unknown
 * key id triggers a refetch (providers rotate keys), at most once a minute per URL so a
 * stream of garbage tokens cannot make us hammer them.
 */
@Slf4j
@Component
public class CachingJwksSource implements JwksSource {

    private static final long TTL_MS = Duration.ofHours(1).toMillis();
    private static final long MIN_REFETCH_MS = Duration.ofMinutes(1).toMillis();

    private record Entry(Map<String, PublicKey> keys, long fetchedAt) {}

    private final Map<String, Entry> cache = new HashMap<>();
    private final RestClient http = RestClient.create();

    @Override
    public synchronized Optional<PublicKey> find(String url, String kid) {
        long now = System.currentTimeMillis();
        Entry e = cache.get(url);
        if (e != null && now - e.fetchedAt < TTL_MS && e.keys.containsKey(kid)) {
            return Optional.of(e.keys.get(kid));
        }
        if (e == null || now - e.fetchedAt >= MIN_REFETCH_MS) {
            e = fetch(url, now, e);
        }
        return Optional.ofNullable(e == null ? null : e.keys.get(kid));
    }

    @SuppressWarnings("unchecked")
    private Entry fetch(String url, long now, Entry previous) {
        try {
            Map<String, Object> body = http.get().uri(url).retrieve().body(Map.class);
            Map<String, PublicKey> keys = new HashMap<>();
            for (Map<String, Object> k : (List<Map<String, Object>>) body.get("keys")) {
                if (!"RSA".equals(k.get("kty")) || k.get("kid") == null) continue;
                BigInteger n = new BigInteger(1, Base64.getUrlDecoder().decode((String) k.get("n")));
                BigInteger ex = new BigInteger(1, Base64.getUrlDecoder().decode((String) k.get("e")));
                keys.put((String) k.get("kid"), KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, ex)));
            }
            Entry fresh = new Entry(keys, now);
            cache.put(url, fresh);
            return fresh;
        } catch (Exception ex) {
            log.warn("Could not fetch JWKS from {}: {}", url, ex.toString());
            // Keep serving the old keys, but remember we tried so we back off.
            Entry kept = previous == null ? null : new Entry(previous.keys, now);
            if (kept != null) cache.put(url, kept);
            return kept;
        }
    }
}

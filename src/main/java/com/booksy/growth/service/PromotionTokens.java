package com.booksy.growth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Signed impression tokens (ADS-01): the server hands one out per promoted slot it serves, and a
 * count can only happen against a token it signed. The HMAC key is generated on first use and
 * kept in {@code platform_settings} (never in git); two instances racing both read the winner.
 * The same key hashes viewer ids and IPs, so a stored value cannot be reversed to a raw one.
 */
@Slf4j
@Component
public class PromotionTokens {

    static final String KEY_SETTING = "ads.hmac_key";
    static final Set<String> PLACEMENTS = Set.of("home", "list", "search");

    /** What a token says. {@code viewerKey} is empty when the list was rendered with no viewer known. */
    public record Claims(long promotionId, String placement, int position, long servedAtEpochSec, String viewerKey) {}

    private final JdbcTemplate jdbc;
    private volatile byte[] key;

    public PromotionTokens(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String sign(Claims c) {
        String payload = c.promotionId() + "|" + c.placement() + "|" + c.position() + "|" + c.servedAtEpochSec()
                + "|" + (c.viewerKey() == null ? "" : c.viewerKey());
        String body = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return "v1." + body + "." + mac(body);
    }

    /** Empty for anything that is not exactly what {@link #sign} produced. */
    public Optional<Claims> verify(String token) {
        try {
            if (token == null || token.length() > 600) return Optional.empty();
            String[] parts = token.split("\\.");
            if (parts.length != 3 || !"v1".equals(parts[0])) return Optional.empty();
            byte[] expected = mac(parts[1]).getBytes(StandardCharsets.UTF_8);
            if (!MessageDigest.isEqual(expected, parts[2].getBytes(StandardCharsets.UTF_8))) return Optional.empty();
            String[] f = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8).split("\\|", -1);
            if (f.length != 5 || !PLACEMENTS.contains(f[1])) return Optional.empty();
            return Optional.of(new Claims(Long.parseLong(f[0]), f[1], Integer.parseInt(f[2]), Long.parseLong(f[3]), f[4]));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Keyed hash for ids and IPs: {@code purpose} separates the namespaces (user, anon, ip). */
    public String hash(String purpose, String value) {
        return mac(purpose + ":" + value);
    }

    private String mac(String data) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key(), "HmacSHA256"));
            return HexFormat.of().formatHex(m.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException("HMAC unavailable", e);
        }
    }

    private byte[] key() {
        byte[] k = key;
        if (k != null) return k;
        synchronized (this) {
            if (key != null) return key;
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, KEY_SETTING);
            if (v.isEmpty() || v.get(0) == null || v.get(0).isBlank()) {
                byte[] fresh = new byte[32];
                new SecureRandom().nextBytes(fresh);
                jdbc.update("INSERT INTO platform_settings (key, value) VALUES (?, ?) ON CONFLICT (key) DO NOTHING",
                        KEY_SETTING, Base64.getEncoder().encodeToString(fresh));
                v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, KEY_SETTING);
                log.info("Generated the promotion measurement signing key");
            }
            key = Base64.getDecoder().decode(v.get(0));
            return key;
        }
    }
}

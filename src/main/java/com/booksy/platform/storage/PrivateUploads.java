package com.booksy.platform.storage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * W1-09: uploads that are personal data (client before/after photos) are never served by their
 * bare public URL. The API hands out a short-lived signed link instead —
 * {@code /api/public/uploads/<id>.jpg?exp=<epoch s>&sig=<hmac>} — which an {@code <img>} can load
 * without a bearer token, and which stops working after {@link #TTL}. Only an endpoint that has
 * already checked the salon (tenant filter) produces one.
 */
@Component
public class PrivateUploads {

    public static final Duration TTL = Duration.ofHours(1);

    private final byte[] key;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public PrivateUploads(@Value("${app.uploads.signing-key:}") String configured) {
        this(configured, Clock.systemUTC());
    }

    PrivateUploads(String configured, Clock clock) {
        if (configured != null && !configured.isBlank()) {
            this.key = configured.getBytes(StandardCharsets.UTF_8);
        } else {
            // Never fail startup on config: without a key, links simply die on restart.
            this.key = new byte[32];
            new SecureRandom().nextBytes(this.key);
        }
        this.clock = clock;
    }

    /** {@code url} (one of our upload URLs) with a fresh signature; anything else unchanged. */
    public String sign(String url) {
        if (url == null || !url.startsWith(ImageStorage.URL_PREFIX)) return url;
        String name = url.substring(ImageStorage.URL_PREFIX.length());
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        long exp = clock.instant().plus(TTL).getEpochSecond();
        return ImageStorage.URL_PREFIX + name + "?exp=" + exp + "&sig=" + mac(name, exp);
    }

    /** True when {@code sig} was made here for {@code name} and {@code exp} has not passed. */
    public boolean valid(String name, Long exp, String sig) {
        if (name == null || exp == null || sig == null) return false;
        if (clock.instant().getEpochSecond() > exp) return false;
        return MessageDigest.isEqual(mac(name.toLowerCase(java.util.Locale.ROOT), exp).getBytes(StandardCharsets.US_ASCII),
                sig.getBytes(StandardCharsets.US_ASCII));
    }

    private String mac(String name, long exp) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] d = m.doFinal((name.toLowerCase(java.util.Locale.ROOT) + "|" + exp).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}

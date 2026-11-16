package com.booksy.platform.consent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Optional;
import java.util.Set;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The credential in an unsubscribe link: "email|consentType" plus an HMAC of it, so the link
 * needs no login, does exactly one thing (opt that address out of that one kind of mail) and
 * cannot be made for somebody else's address without the server secret. No expiry on purpose:
 * an old email must still be able to unsubscribe.
 */
@Component
public class UnsubscribeLinks {

    /** The only consent types a link may withdraw. */
    public static final Set<String> TYPES = Set.of("marketing_email", "owner_tips");

    public record Claim(String email, String type) {}

    private final byte[] key;
    private final String siteUrl;

    public UnsubscribeLinks(@Value("${support.link-secret:${jwt.secret:}}") String secret,
                            @Value("${app.site-url:}") String siteUrl) {
        this.key = (secret == null || secret.isBlank()
                ? java.util.UUID.randomUUID().toString()
                : "unsubscribe-link|" + secret).getBytes(StandardCharsets.UTF_8);
        this.siteUrl = siteUrl == null ? "" : siteUrl.replaceAll("/+$", "");
    }

    public String token(String email, String type) {
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                (email.trim().toLowerCase() + "|" + type).getBytes(StandardCharsets.UTF_8));
        return payload + "." + sign(payload);
    }

    public String url(String email, String type) {
        return siteUrl + "/unsubscribe?t=" + token(email, type);
    }

    /** The claim when the signature is genuine and the type is one we allow; empty otherwise. */
    public Optional<Claim> verify(String token) {
        try {
            if (token == null) return Optional.empty();
            int dot = token.indexOf('.');
            if (dot <= 0 || dot == token.length() - 1) return Optional.empty();
            String payload = token.substring(0, dot);
            if (!MessageDigest.isEqual(sign(payload).getBytes(StandardCharsets.UTF_8),
                    token.substring(dot + 1).getBytes(StandardCharsets.UTF_8))) {
                return Optional.empty();
            }
            String[] parts = new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8).split("\\|", 2);
            if (parts.length != 2 || parts[0].isBlank() || !TYPES.contains(parts[1])) return Optional.empty();
            return Optional.of(new Claim(parts[0], parts[1]));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private String sign(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

package com.booksy.growth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.OptionalLong;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * FG-B-07: the tracked link in a campaign message. The token is the recipient row id plus an HMAC
 * of it, so a link cannot be made for another recipient without the server secret. It redirects
 * only to the sending salon's own page (never to an address in the token), so it is no open redirect.
 */
@Component
public class CampaignLinks {

    private final byte[] key;
    private final String siteUrl;

    public CampaignLinks(@Value("${support.link-secret:${jwt.secret:}}") String secret,
                         @Value("${app.site-url:}") String siteUrl) {
        this.key = (secret == null || secret.isBlank()
                ? java.util.UUID.randomUUID().toString()
                : "campaign-link|" + secret).getBytes(StandardCharsets.UTF_8);
        this.siteUrl = siteUrl == null ? "" : siteUrl.replaceAll("/+$", "");
    }

    public String siteUrl() {
        return siteUrl;
    }

    /** The click link for one recipient, or empty when the site address is not configured. */
    public String url(long recipientId) {
        if (siteUrl.isBlank()) return "";
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(String.valueOf(recipientId).getBytes(StandardCharsets.UTF_8));
        return siteUrl + "/api/public/campaign-click/" + payload + "." + sign(payload);
    }

    public OptionalLong verify(String token) {
        try {
            if (token == null) return OptionalLong.empty();
            int dot = token.indexOf('.');
            if (dot <= 0 || dot == token.length() - 1) return OptionalLong.empty();
            String payload = token.substring(0, dot);
            if (!MessageDigest.isEqual(sign(payload).getBytes(StandardCharsets.UTF_8),
                    token.substring(dot + 1).getBytes(StandardCharsets.UTF_8))) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(Long.parseLong(new String(Base64.getUrlDecoder().decode(payload), StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return OptionalLong.empty();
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

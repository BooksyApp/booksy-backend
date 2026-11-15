package com.booksy.support.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.booksy.support.model.SupportTicket;

/**
 * The only credential a signed-out requester has: an HMAC over the ticket reference and
 * email, carried in the link we email them. It cannot be derived from the (guessable)
 * reference, and a leaked link exposes that one thread and nothing else.
 */
@Component
public class GuestLinks {

    private final byte[] key;
    private final String siteUrl;

    public GuestLinks(@Value("${support.link-secret:${jwt.secret:}}") String secret,
                      @Value("${app.site-url:}") String siteUrl) {
        // Never fail startup over this (a missing secret only means links die on restart).
        byte[] k = secret == null || secret.isBlank()
                ? java.util.UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8)
                : ("support-ticket-link|" + secret).getBytes(StandardCharsets.UTF_8);
        this.key = k;
        this.siteUrl = siteUrl == null ? "" : siteUrl.replaceAll("/+$", "");
    }

    public String token(String ref, String email) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] sig = mac.doFinal((ref + "|" + email.trim().toLowerCase()).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(sig);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean valid(SupportTicket t, String token) {
        if (token == null || token.isBlank() || t == null) return false;
        return MessageDigest.isEqual(token(t.ref(), t.email()).getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    public String url(SupportTicket t) {
        return siteUrl + "/support/ticket/" + t.ref() + "?t=" + token(t.ref(), t.email());
    }
}

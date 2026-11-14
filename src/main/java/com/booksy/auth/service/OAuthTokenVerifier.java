package com.booksy.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Verifies Google / Apple ID tokens ourselves: RS256 signature against the provider's
 * published keys, issuer, audience (our configured client ids) and expiry.
 */
@Component
public class OAuthTokenVerifier {

    static final String GOOGLE_JWKS = "https://www.googleapis.com/oauth2/v3/certs";
    static final String APPLE_JWKS = "https://appleid.apple.com/auth/keys";
    static final Set<String> GOOGLE_ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");
    static final String APPLE_ISSUER = "https://appleid.apple.com";

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JwksSource jwks;
    private final List<String> googleIds;
    private final List<String> appleIds;

    @Autowired
    public OAuthTokenVerifier(JwksSource jwks,
                              @Value("${app.oauth.google-client-ids:}") String googleIds,
                              @Value("${app.oauth.apple-client-ids:}") String appleIds) {
        this.jwks = jwks;
        this.googleIds = split(googleIds);
        this.appleIds = split(appleIds);
    }

    private static List<String> split(String csv) {
        if (csv == null) return List.of();
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public boolean isConfigured(String provider) {
        return !clientIds(provider).isEmpty();
    }

    /** The id the web needs to render the button, or null when the provider is off. */
    public String primaryClientId(String provider) {
        List<String> ids = clientIds(provider);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private List<String> clientIds(String provider) {
        return switch (provider) {
            case "google" -> googleIds;
            case "apple" -> appleIds;
            default -> List.of();
        };
    }

    public OAuthIdentity verify(String provider, String idToken) {
        List<String> ids = clientIds(provider);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not configured");
        if (idToken == null || idToken.isBlank()) throw invalid();
        boolean google = "google".equals(provider);
        try {
            String kid = headerKid(idToken);
            PublicKey key = jwks.find(google ? GOOGLE_JWKS : APPLE_JWKS, kid).orElseThrow(OAuthTokenVerifier::invalid);
            // parseSignedClaims rejects unsigned tokens; verifyWith(RSA key) rejects HMAC
            // "alg confusion"; expiry is checked by the parser (with 60 s of clock skew).
            Claims c = Jwts.parser().verifyWith(key).clockSkewSeconds(60).build()
                    .parseSignedClaims(idToken).getPayload();

            String iss = c.getIssuer();
            boolean issOk = google ? iss != null && GOOGLE_ISSUERS.contains(iss) : APPLE_ISSUER.equals(iss);
            if (!issOk) throw invalid();
            Set<String> aud = c.getAudience();
            if (aud == null || aud.stream().noneMatch(ids::contains)) throw invalid();

            String email = c.get("email", String.class);
            if (email == null || email.isBlank()) throw invalid();
            Object ev = c.get("email_verified");
            boolean verified = ev == null ? !google : "true".equalsIgnoreCase(String.valueOf(ev));
            if (!verified) throw invalid();   // Google requires it; Apple only when it says false
            return new OAuthIdentity(provider, c.getSubject(), email.trim().toLowerCase(),
                    c.get("given_name", String.class), c.get("family_name", String.class));
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw invalid();
        }
    }

    @SuppressWarnings("unchecked")
    private static String headerKid(String token) throws Exception {
        String[] parts = token.split("\\.");
        if (parts.length != 3 || parts[2].isEmpty()) throw invalid();   // unsigned / malformed
        Map<String, Object> h = JSON.readValue(
                new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8), Map.class);
        if (!"RS256".equals(h.get("alg")) || h.get("kid") == null) throw invalid();
        return String.valueOf(h.get("kid"));
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid sign-in token");
    }
}

package com.booksy.notification.service;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Web push (RFC 8030 + VAPID RFC 8292 + message encryption RFC 8291), JDK crypto only.
 *
 * <p>The VAPID key pair is generated on first use and kept in platform_settings
 * ({@code push.vapid_public}, {@code push.vapid_private}); it is never in source or config and
 * the private half is never returned by any endpoint. A subscription (what the browser's
 * PushManager gives the site) is stored as its JSON in device_tokens with platform WEB.
 */
@Service
@Slf4j
public class WebPushService {

    static final String PUB_KEY = "push.vapid_public";
    static final String PRIV_KEY = "push.vapid_private";
    /** Push services only: a subscription's endpoint is client-supplied, so it must not become an SSRF hook. */
    private static final List<String> ALLOWED_HOST_SUFFIXES = List.of(
            "fcm.googleapis.com", "push.services.mozilla.com", "notify.windows.com", "push.apple.com");

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RNG = new SecureRandom();
    private static final Base64.Encoder B64 = Base64.getUrlEncoder().withoutPadding();

    private final JdbcTemplate jdbc;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private volatile KeyPair vapid;

    @Autowired
    public WebPushService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** What the browser needs to subscribe (applicationServerKey), base64url. Generates the keys on first call. */
    public String publicKey() {
        return b64(ensureKeys().getPublic());
    }

    /** A subscription JSON a browser could really have produced and that points at a known push service. */
    public static boolean validSubscription(String json) {
        try {
            JsonNode n = JSON.readTree(json);
            String endpoint = n.path("endpoint").asText("");
            URI u = URI.create(endpoint);
            if (!"https".equals(u.getScheme()) || u.getHost() == null || u.getUserInfo() != null) return false;
            String host = u.getHost().toLowerCase();
            if (ALLOWED_HOST_SUFFIXES.stream().noneMatch(s -> host.equals(s) || host.endsWith("." + s))) return false;
            byte[] p256dh = Base64.getUrlDecoder().decode(n.path("keys").path("p256dh").asText(""));
            byte[] auth = Base64.getUrlDecoder().decode(n.path("keys").path("auth").asText(""));
            return p256dh.length == 65 && p256dh[0] == 4 && auth.length == 16;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isSubscription(String token) {
        return token != null && token.startsWith("{");
    }

    /** @return the push service's HTTP status, or -1 when it could not be sent. 404/410 mean the subscription is gone. */
    public int send(String subscriptionJson, String title, String body) {
        try {
            if (!validSubscription(subscriptionJson)) return 410;
            JsonNode n = JSON.readTree(subscriptionJson);
            String endpoint = n.path("endpoint").asText();
            byte[] uaPublic = Base64.getUrlDecoder().decode(n.path("keys").path("p256dh").asText());
            byte[] authSecret = Base64.getUrlDecoder().decode(n.path("keys").path("auth").asText());
            String text = body == null ? "" : body.strip().split("\\R", 2)[0];
            if (text.length() > 140) text = text.substring(0, 139) + "…";
            byte[] payload = JSON.writeValueAsBytes(java.util.Map.of(
                    "title", title == null ? "booqi" : title, "body", text, "url", "/activity"));
            byte[] encrypted = encrypt(payload, uaPublic, authSecret);

            KeyPair keys = ensureKeys();
            URI u = URI.create(endpoint);
            String aud = u.getScheme() + "://" + u.getAuthority();
            String jwt = vapidJwt(aud, keys.getPrivate());
            HttpRequest req = HttpRequest.newBuilder(u)
                    .header("Content-Encoding", "aes128gcm")
                    .header("Content-Type", "application/octet-stream")
                    .header("TTL", "86400")
                    .header("Urgency", "normal")
                    .header("Authorization", "vapid t=" + jwt + ", k=" + b64(keys.getPublic()))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(encrypted))
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<Void> res = http.send(req, HttpResponse.BodyHandlers.discarding());
            if (res.statusCode() / 100 != 2) log.warn("Web push refused with status {}", res.statusCode());
            return res.statusCode();
        } catch (Exception e) {
            log.warn("Web push failed: {}", e.toString());
            return -1;
        }
    }

    // ---- RFC 8291 -------------------------------------------------------------------

    static byte[] encrypt(byte[] payload, byte[] uaPublic, byte[] authSecret) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair as = g.generateKeyPair();
        byte[] asPublic = uncompressed((ECPublicKey) as.getPublic());

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(as.getPrivate());
        ka.doPhase(publicFromBytes(uaPublic), true);
        byte[] ecdh = ka.generateSecret();

        byte[] keyInfo = concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPublic, asPublic);
        byte[] ikm = hkdf(authSecret, ecdh, keyInfo, 32);
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] cek = hkdf(salt, ikm, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = hkdf(salt, ikm, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] cipher = c.doFinal(concat(payload, new byte[] {2}));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(salt);
        out.write(ByteBuffer.allocate(4).putInt(4096).array());
        out.write(asPublic.length);
        out.write(asPublic);
        out.write(cipher);
        return out.toByteArray();
    }

    private static byte[] hkdf(byte[] salt, byte[] ikm, byte[] info, int len) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 1);
        byte[] t = mac.doFinal();
        return java.util.Arrays.copyOf(t, len);
    }

    // ---- VAPID ----------------------------------------------------------------------

    private static String vapidJwt(String aud, PrivateKey key) throws Exception {
        String header = B64.encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
        String claims = B64.encodeToString(JSON.writeValueAsBytes(java.util.Map.of(
                "aud", aud, "exp", Instant.now().plusSeconds(12 * 3600).getEpochSecond(),
                "sub", "mailto:support@getbooqi.tech")));
        Signature s = Signature.getInstance("SHA256withECDSAinP1363Format");
        s.initSign(key);
        s.update((header + "." + claims).getBytes(StandardCharsets.US_ASCII));
        return header + "." + claims + "." + B64.encodeToString(s.sign());
    }

    // ---- key storage ----------------------------------------------------------------

    private KeyPair ensureKeys() {
        KeyPair k = vapid;
        if (k != null) return k;
        synchronized (this) {
            if (vapid != null) return vapid;
            Optional<KeyPair> stored = load();
            if (stored.isEmpty()) {
                try {
                    KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                    g.initialize(new ECGenParameterSpec("secp256r1"));
                    KeyPair fresh = g.generateKeyPair();
                    // Two instances starting together: the first insert wins, both then read it back.
                    jdbc.update("INSERT INTO platform_settings (key, value) VALUES (?, ?) ON CONFLICT (key) DO NOTHING",
                            PRIV_KEY, B64.encodeToString(scalar(((ECPrivateKey) fresh.getPrivate()).getS())));
                    jdbc.update("INSERT INTO platform_settings (key, value) VALUES (?, ?) ON CONFLICT (key) DO NOTHING",
                            PUB_KEY, b64(fresh.getPublic()));
                    stored = load();
                    log.info("Generated web push VAPID keys");
                } catch (Exception e) {
                    throw new IllegalStateException("Could not create VAPID keys", e);
                }
            }
            vapid = stored.orElseThrow(() -> new IllegalStateException("VAPID keys missing"));
            return vapid;
        }
    }

    private Optional<KeyPair> load() {
        try {
            List<String> priv = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, PRIV_KEY);
            if (priv.isEmpty() || priv.get(0) == null || priv.get(0).isBlank()) return Optional.empty();
            BigInteger s = new BigInteger(1, Base64.getUrlDecoder().decode(priv.get(0)));
            ECParameterSpec spec = curve();
            KeyFactory kf = KeyFactory.getInstance("EC");
            PrivateKey pk = kf.generatePrivate(new ECPrivateKeySpec(s, spec));
            List<String> pubs = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, PUB_KEY);
            if (pubs.isEmpty() || pubs.get(0) == null || pubs.get(0).isBlank()) return Optional.empty();
            PublicKey pub = publicFromBytes(Base64.getUrlDecoder().decode(pubs.get(0)));
            return Optional.of(new KeyPair(pub, pk));
        } catch (Exception e) {
            log.warn("Stored VAPID key unreadable: {}", e.toString());
            return Optional.empty();
        }
    }

    // ---- encoding helpers -----------------------------------------------------------

    private static ECParameterSpec curve() throws Exception {
        AlgorithmParameters ap = AlgorithmParameters.getInstance("EC");
        ap.init(new ECGenParameterSpec("secp256r1"));
        return ap.getParameterSpec(ECParameterSpec.class);
    }

    private static byte[] scalar(BigInteger s) {
        byte[] raw = s.toByteArray();
        byte[] out = new byte[32];
        int n = Math.min(raw.length, 32);
        System.arraycopy(raw, raw.length - n, out, 32 - n, n);
        return out;
    }

    static byte[] uncompressed(ECPublicKey k) {
        byte[] out = new byte[65];
        out[0] = 4;
        System.arraycopy(scalar(k.getW().getAffineX()), 0, out, 1, 32);
        System.arraycopy(scalar(k.getW().getAffineY()), 0, out, 33, 32);
        return out;
    }

    private static PublicKey publicFromBytes(byte[] b) throws Exception {
        ECPoint w = new ECPoint(new BigInteger(1, java.util.Arrays.copyOfRange(b, 1, 33)),
                new BigInteger(1, java.util.Arrays.copyOfRange(b, 33, 65)));
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, curve()));
    }

    private static String b64(PublicKey k) {
        return B64.encodeToString(uncompressed((ECPublicKey) k));
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.writeBytes(p);
        return o.toByteArray();
    }
}

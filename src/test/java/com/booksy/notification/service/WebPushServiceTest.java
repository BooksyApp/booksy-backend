package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Base64;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;

/** Web push: RFC 8291 encryption decrypts as a browser would, and only real push services are accepted. */
class WebPushServiceTest {

    @Test
    void encryptedPayloadDecryptsWithTheSubscribersKey() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair ua = g.generateKeyPair();
        byte[] uaPub = WebPushService.uncompressed((ECPublicKey) ua.getPublic());
        byte[] auth = new byte[16];
        new java.security.SecureRandom().nextBytes(auth);

        byte[] msg = WebPushService.encrypt("hello booqi".getBytes(StandardCharsets.UTF_8), uaPub, auth);

        byte[] salt = Arrays.copyOfRange(msg, 0, 16);
        assertThat(ByteBuffer.wrap(msg, 16, 4).getInt()).isEqualTo(4096);
        int idLen = msg[20] & 0xff;
        assertThat(idLen).isEqualTo(65);
        byte[] asPub = Arrays.copyOfRange(msg, 21, 21 + idLen);
        byte[] cipher = Arrays.copyOfRange(msg, 21 + idLen, msg.length);

        java.security.spec.ECPoint w = new java.security.spec.ECPoint(
                new java.math.BigInteger(1, Arrays.copyOfRange(asPub, 1, 33)),
                new java.math.BigInteger(1, Arrays.copyOfRange(asPub, 33, 65)));
        java.security.AlgorithmParameters ap = java.security.AlgorithmParameters.getInstance("EC");
        ap.init(new ECGenParameterSpec("secp256r1"));
        var spec = ap.getParameterSpec(java.security.spec.ECParameterSpec.class);
        var asKey = java.security.KeyFactory.getInstance("EC").generatePublic(new java.security.spec.ECPublicKeySpec(w, spec));
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(ua.getPrivate());
        ka.doPhase(asKey, true);
        byte[] ecdh = ka.generateSecret();

        byte[] keyInfo = cat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPub, asPub);
        byte[] ikm = hkdf(auth, ecdh, keyInfo, 32);
        byte[] cek = hkdf(salt, ikm, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = hkdf(salt, ikm, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] plain = c.doFinal(cipher);

        assertThat(plain[plain.length - 1]).isEqualTo((byte) 2);
        assertThat(new String(plain, 0, plain.length - 1, StandardCharsets.UTF_8)).isEqualTo("hello booqi");
    }

    @Test
    void onlyKnownPushServicesAreAcceptedAsSubscriptions() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        String p256dh = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(WebPushService.uncompressed((ECPublicKey) g.generateKeyPair().getPublic()));
        String auth = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);
        String keys = "\"keys\":{\"p256dh\":\"" + p256dh + "\",\"auth\":\"" + auth + "\"}";

        assertThat(WebPushService.validSubscription("{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/abc\"," + keys + "}")).isTrue();
        assertThat(WebPushService.validSubscription("{\"endpoint\":\"https://updates.push.services.mozilla.com/wpush/v2/x\"," + keys + "}")).isTrue();
        assertThat(WebPushService.validSubscription("{\"endpoint\":\"http://fcm.googleapis.com/x\"," + keys + "}")).isFalse();
        assertThat(WebPushService.validSubscription("{\"endpoint\":\"https://169.254.169.254/latest\"," + keys + "}")).isFalse();
        assertThat(WebPushService.validSubscription("{\"endpoint\":\"https://evil.example/fcm.googleapis.com\"," + keys + "}")).isFalse();
        assertThat(WebPushService.validSubscription("{\"endpoint\":\"https://fcm.googleapis.com.evil.example/x\"," + keys + "}")).isFalse();
        assertThat(WebPushService.validSubscription("not json")).isFalse();
    }

    private static byte[] hkdf(byte[] salt, byte[] ikm, byte[] info, int len) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 1);
        return Arrays.copyOf(mac.doFinal(), len);
    }

    private static byte[] cat(byte[]... p) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (byte[] b : p) o.writeBytes(b);
        return o.toByteArray();
    }
}

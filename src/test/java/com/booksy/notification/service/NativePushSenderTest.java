package com.booksy.notification.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.security.KeyPairGenerator;
import java.util.Base64;

import org.junit.jupiter.api.Test;

class NativePushSenderTest {

    private static String pem(byte[] der) {
        return "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der) + "\n-----END PRIVATE KEY-----";
    }

    @Test
    void readsAnApnsStyleEcKeyAndAServiceAccountRsaKey() throws Exception {
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(256);
        assertNotNull(NativePushSender.pkcs8(pem(ec.generateKeyPair().getPrivate().getEncoded()), "EC"));
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        // service-account JSON stores the PEM with literal \n sequences
        assertNotNull(NativePushSender.pkcs8(pem(rsa.generateKeyPair().getPrivate().getEncoded()).replace("\n", "\\n"), "RSA"));
    }

    @Test
    void withoutCredentialsNothingIsSentAndNothingThrows() {
        NativePushSender s = new NativePushSender();
        assertFalse(s.fcmConfigured());
        assertFalse(s.apnsConfigured());
        assertEquals(NativePushSender.Outcome.NOT_CONFIGURED, s.sendAndroid("tok", "t", "b", "bookings", java.util.Map.of()));
        assertEquals(NativePushSender.Outcome.NOT_CONFIGURED, s.sendIos("tok", "t", "b", java.util.Map.of()));
    }
}

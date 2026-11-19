package com.booksy.notification.channel;

import java.util.List;

import org.springframework.stereotype.Component;

/** The staging sink: accepts and sends nothing; the gateway records the rendered text in the Test outbox. */
@Component
public class TestWhatsAppProvider implements WhatsAppProvider {
    @Override public String id() { return "test"; }
    @Override public boolean configured() { return true; }
    @Override public Delivery send(String toDigits, String templateName, String lang, List<String> params) { return Delivery.sent(); }
}

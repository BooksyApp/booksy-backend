package com.booksy.notification.channel;

import org.springframework.stereotype.Component;

/** The staging sink: accepts everything and sends nothing; the gateway records it in the Test outbox. */
@Component
public class TestSmsProvider implements SmsProvider {
    @Override public String id() { return "test"; }
    @Override public boolean configured() { return true; }
    @Override public Delivery send(String toDigits, String text, MessageText.Analysis analysis) { return Delivery.sent(); }
}

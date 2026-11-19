package com.booksy.notification.channel;

/** One way of sending a text message. Real gateways plug in behind this with admin-entered credentials. */
public interface SmsProvider {
    /** Matches platform_settings sms.provider. */
    String id();

    /** Everything the provider needs is entered. */
    boolean configured();

    Delivery send(String toDigits, String text, MessageText.Analysis analysis);
}

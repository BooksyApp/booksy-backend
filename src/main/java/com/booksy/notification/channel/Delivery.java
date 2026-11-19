package com.booksy.notification.channel;

/** What a provider answered for one message. */
public record Delivery(boolean ok, String error) {
    public static Delivery sent() { return new Delivery(true, null); }
    public static Delivery failed(String why) { return new Delivery(false, why); }
}

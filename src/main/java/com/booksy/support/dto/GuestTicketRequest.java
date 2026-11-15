package com.booksy.support.dto;

/** Body of a ticket opened without an account. {@code website} is the honeypot: humans leave it empty. */
public record GuestTicketRequest(String email, String name, String category, String subject, String message,
                                 String locale, String website) {
}

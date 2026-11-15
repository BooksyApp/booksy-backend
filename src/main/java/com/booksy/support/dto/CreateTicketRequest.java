package com.booksy.support.dto;

/** Body of a ticket opened by a signed-in user (the requester is taken from the token). */
public record CreateTicketRequest(String category, String subject, String message, String bookingRef, String locale) {
}

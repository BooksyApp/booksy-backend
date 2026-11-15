package com.booksy.support.dto;

/** An ops reply. {@code internal} makes it a note the requester never sees; {@code status} optionally moves the ticket too. */
public record AdminReplyRequest(String body, boolean internal, String status) {
}

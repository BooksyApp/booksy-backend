package com.booksy.booking.dto;

import jakarta.validation.constraints.Size;

/** A customer's answer to one of the service's questions, matched on the question text. */
public record BookingAnswer(@Size(max = 300) String question, @Size(max = 1000) String answer) {}

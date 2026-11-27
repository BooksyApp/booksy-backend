package com.booksy.staff.api;

import java.time.LocalTime;

/** A wall-clock interval on one date, {@code [start, end)}; an {@code end} of 00:00 means midnight. */
public record TimeSpan(LocalTime start, LocalTime end) {}

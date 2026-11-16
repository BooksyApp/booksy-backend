package com.booksy.support.dto;

import java.time.Instant;

public record MessageView(java.util.UUID id, String authorType, String authorName, String body, boolean internal, Instant createdAt) {
}

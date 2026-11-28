package com.booksy.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import com.booksy.messaging.dto.MessagingDto;

/** M-13: a message carries an absolute instant next to the zone-less wall clock, so clients show local time. */
class WireInstantTest {

    @Test
    void messageJsonHasSentAtInstantEndingInZ() throws Exception {
        ObjectMapper json = new ObjectMapper().registerModule(new JavaTimeModule());
        var m = new MessagingDto.MessageView(UUID.randomUUID(), true, "hi", LocalDateTime.of(2026, 11, 28, 15, 42));
        String out = json.writeValueAsString(m);
        assertThat(out).contains("\"sentAtInstant\":\"2026-11-28T15:42:00Z\"").contains("\"sentAt\"");
    }
}

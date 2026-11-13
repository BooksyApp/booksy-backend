package com.booksy.booking.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

class AppointmentJsonTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void serializesPublicUuidAsIdAndNeverTheNumericId() throws Exception {
        Appointment a = new Appointment();
        a.setId(42L);
        UUID publicId = UUID.randomUUID();
        a.setPublicId(publicId);

        JsonNode json = mapper.readTree(mapper.writeValueAsString(a));

        assertThat(json.get("id").asText()).isEqualTo(publicId.toString());
        assertThat(json.get("id").isTextual()).isTrue();
        assertThat(json.has("publicId")).isFalse();
        assertThat(json.toString()).doesNotContain("42,").doesNotContain(":42}");
    }

    @Test
    void incomingIdDoesNotSetTheNumericId() throws Exception {
        Appointment a = mapper.readValue("{\"id\":\"" + UUID.randomUUID() + "\"}", Appointment.class);
        assertThat(a.getId()).isNull();
    }
}

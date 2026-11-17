package com.booksy.platform.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class SalonSupportControllerTest {

    @Test
    void numberNormalisedPriorityForLiveIlk100AndEmptyWhenUnset() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString())).thenReturn(List.of(
                Map.of("key", "support.whatsapp", "value", "+994 50 123-45-67"),
                Map.of("key", "support.email", "value", " help@booqi.az ")));
        when(jdbc.queryForList(anyString(), eq(String.class), eq(7L))).thenReturn(List.of("live"));
        when(jdbc.queryForList(anyString(), eq(String.class), eq(8L))).thenReturn(List.of("applied"));
        SalonSupportController c = new SalonSupportController(jdbc);

        assertThat(c.support(7L)).containsEntry("whatsapp", "994501234567")
                .containsEntry("email", "help@booqi.az").containsEntry("priority", true);
        assertThat(c.support(8L)).containsEntry("priority", false);

        when(jdbc.queryForList(anyString())).thenReturn(List.of());
        assertThat(c.support(8L)).containsEntry("whatsapp", "").containsEntry("email", "");
    }
}

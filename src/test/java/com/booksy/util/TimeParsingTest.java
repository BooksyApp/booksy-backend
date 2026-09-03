package com.booksy.util;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #140: one consistent time/date parser for controller bodies. */
class TimeParsingTest {

    @Test
    void acceptsHourMinute() {
        assertThat(TimeParsing.parseTime("09:30", "t")).isEqualTo(LocalTime.of(9, 30));
    }

    @Test
    void acceptsSingleDigitHour() {
        assertThat(TimeParsing.parseTime("9:05", "t")).isEqualTo(LocalTime.of(9, 5));
    }

    @Test
    void keepsSecondsInsteadOfTruncating() {
        assertThat(TimeParsing.parseTime("09:30:45", "t")).isEqualTo(LocalTime.of(9, 30, 45));
    }

    @Test
    void discardsTrailingOffset() {
        assertThat(TimeParsing.parseTime("09:30:00+02:00", "t")).isEqualTo(LocalTime.of(9, 30));
        assertThat(TimeParsing.parseTime("09:30:00Z", "t")).isEqualTo(LocalTime.of(9, 30));
    }

    @Test
    void trimsWhitespace() {
        assertThat(TimeParsing.parseTime("  08:00 ", "t")).isEqualTo(LocalTime.of(8, 0));
    }

    @Test
    void rejectsGarbageWith400() {
        assertThatThrownBy(() -> TimeParsing.parseTime("not-a-time", "startTime"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("startTime");
        assertThatThrownBy(() -> TimeParsing.parseTime("25:00", "t"))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> TimeParsing.parseTime(null, "t"))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void parseDateAcceptsIsoAndRejectsRest() {
        assertThat(TimeParsing.parseDate("2026-09-04", "d").toString()).isEqualTo("2026-09-04");
        assertThatThrownBy(() -> TimeParsing.parseDate("09/04/2026", "d"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }
}

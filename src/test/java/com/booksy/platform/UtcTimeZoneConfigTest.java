package com.booksy.platform;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

/** #34: the app pins the JVM default time zone to UTC on startup. */
class UtcTimeZoneConfigTest {

    private final TimeZone original = TimeZone.getDefault();

    @AfterEach
    void restore() {
        TimeZone.setDefault(original);
    }

    @Test
    @DisplayName("forceUtc() sets the JVM default to UTC even when it started elsewhere")
    void pinsToUtc() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));

        new UtcTimeZoneConfig().forceUtc();

        assertThat(TimeZone.getDefault().getID()).isEqualTo("UTC");
    }
}

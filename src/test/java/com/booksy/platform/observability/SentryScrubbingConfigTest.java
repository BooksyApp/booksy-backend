package com.booksy.platform.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SentryScrubbingConfigTest {

    @Test
    void masksEmailsPhonesAndTokens() {
        String in = "user ali@example.com phone +994 50 123 45 67 / 0501234567 auth Bearer abc.def-123 at 2026-11-15 22:19:05";
        String out = SentryScrubbingConfig.scrub(in);
        assertThat(out).doesNotContain("ali@example.com", "123 45 67", "0501234567", "abc.def-123");
        assertThat(out).contains("[email]", "[phone]", "Bearer [token]", "2026-11-15 22:19:05");
    }

    @Test
    void nullStaysNull() {
        assertThat(SentryScrubbingConfig.scrub(null)).isNull();
    }
}

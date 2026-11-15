package com.booksy.platform;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SEC-17: what reaches the logs. */
class LogMaskTest {

    @Test
    void emailsAndPhonesAreMasked() {
        assertThat(LogMask.email("anna@salon.az")).isEqualTo("a***@salon.az");
        assertThat(LogMask.email("+994 50 123 45 67")).isEqualTo("***567");
        assertThat(LogMask.email(null)).isEqualTo("?");
        assertThat(LogMask.phone("12")).isEqualTo("***");
    }
}

package com.booksy.platform.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClientPlatformTest {

    @Test
    void parsesKnownValuesCaseInsensitivelyAndTrimmed() {
        assertThat(ClientPlatform.parse("WEB_BOO")).isEqualTo(ClientPlatform.WEB_BOO);
        assertThat(ClientPlatform.parse(" android_boo ")).isEqualTo(ClientPlatform.ANDROID_BOO);
        assertThat(ClientPlatform.parse("Ios_Boo")).isEqualTo(ClientPlatform.IOS_BOO);
    }

    @Test
    void missingBlankOrGarbageIsUnknown() {
        assertThat(ClientPlatform.parse(null)).isEqualTo(ClientPlatform.UNKNOWN);
        assertThat(ClientPlatform.parse("  ")).isEqualTo(ClientPlatform.UNKNOWN);
        assertThat(ClientPlatform.parse("UNKNOWN")).isEqualTo(ClientPlatform.UNKNOWN);
        assertThat(ClientPlatform.parse("<script>")).isEqualTo(ClientPlatform.UNKNOWN);
    }
}

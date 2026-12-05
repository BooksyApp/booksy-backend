package com.booksy.growth.shortlink;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ShortLinkServiceTest {

    @Test
    void acceptsOnlyPathsOnTheSite() {
        assertThat(ShortLinkService.normalizeTarget("/salon/x_123?src=qr")).isEqualTo("/salon/x_123?src=qr");
        assertThat(ShortLinkService.normalizeTarget("https://getbooqi.tech/search?q=a")).isEqualTo("/search?q=a");
        assertThat(ShortLinkService.normalizeTarget("https://www.getbooqi.tech")).isEqualTo("/");
        for (String bad : new String[] {"//evil.com", "/\\evil.com", "https://evil.com/x", "http://getbooqi.tech/",
                "https://getbooqi.tech.evil.com/", "https://user@getbooqi.tech/", "javascript:alert(1)", "evil.com", "",
                "/go/abcdefg", "/a b"}) {
            assertThatThrownBy(() -> ShortLinkService.normalizeTarget(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void appendsUtmAndCodeWithoutOverridingTheTarget() {
        assertThat(ShortLinkService.build("https://getbooqi.tech", "/search", "abc2345", "instagram", "dm", "dec"))
                .isEqualTo("https://getbooqi.tech/search?utm_source=instagram&utm_medium=dm&utm_campaign=dec&s=abc2345");
        assertThat(ShortLinkService.build("https://getbooqi.tech", "/salon/x?utm_source=own#top", "abc2345", "instagram", null, null))
                .isEqualTo("https://getbooqi.tech/salon/x?utm_source=own&s=abc2345#top");
    }

    @Test
    void classifiesDevicesWithoutKeepingTheAgent() {
        assertThat(ShortLinkService.device("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0)")).isEqualTo("ios");
        assertThat(ShortLinkService.device("Mozilla/5.0 (Linux; Android 14)")).isEqualTo("android");
        assertThat(ShortLinkService.device("Mozilla/5.0 (Macintosh; Intel Mac OS X)")).isEqualTo("desktop");
        assertThat(ShortLinkService.device(null)).isEqualTo("other");
    }
}

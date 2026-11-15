package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** SEC-23: links and images a salon sets on its public page. */
class BusinessLinkSafetyTest {

    @Test
    void websiteMustBeHttp() {
        assertThat(BusinessService.safeWebsite("https://salon.az")).isEqualTo("https://salon.az");
        assertThat(BusinessService.safeWebsite("salon.az/book")).isEqualTo("https://salon.az/book");
        assertThat(BusinessService.safeWebsite(null)).isNull();
        assertThat(BusinessService.safeWebsite("")).isEmpty();
        for (String bad : new String[] {"javascript:alert(1)", "JaVaScRiPt:alert(1)", "data:text/html,x", "//evil.com",
                "https://x.az/\"><script>"}) {
            assertThatThrownBy(() -> BusinessService.safeWebsite(bad)).isInstanceOf(ResponseStatusException.class);
        }
    }

    @Test
    void imagesAreUploadsOrHttp() {
        assertThat(BusinessService.safeImageUrl("/api/public/uploads/ab.jpg")).isEqualTo("/api/public/uploads/ab.jpg");
        assertThat(BusinessService.safeImageUrl("https://cdn.x/y.jpg")).isEqualTo("https://cdn.x/y.jpg");
        assertThat(BusinessService.safeImageUrl("")).isEmpty();
        for (String bad : new String[] {"javascript:alert(1)", "data:image/svg+xml,<svg onload=alert(1)>",
                "/api/public/uploads/../../etc/passwd", "file:///etc/passwd"}) {
            assertThatThrownBy(() -> BusinessService.safeImageUrl(bad)).isInstanceOf(ResponseStatusException.class);
        }
    }
}

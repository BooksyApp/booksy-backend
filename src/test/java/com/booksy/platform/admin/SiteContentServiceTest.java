package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** What an operator may put on the public site: plain text, https or relative links, known kinds. */
class SiteContentServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SiteContentService svc = new SiteContentService(jdbc);

    @Test
    void linksAreHttpsOrRelativeOnly() {
        assertThat(SiteContentService.safeUrl("https://booqi.az/x?a=1", "Link")).isEqualTo("https://booqi.az/x?a=1");
        assertThat(SiteContentService.safeUrl("/salons", "Link")).isEqualTo("/salons");
        assertThat(SiteContentService.safeUrl(null, "Link")).isNull();
        for (String bad : List.of("javascript:alert(1)", "data:text/html,x", "http://insecure.az", "//evil.com", "/a b"))
            assertThatThrownBy(() -> SiteContentService.safeUrl(bad, "Link")).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void createRejectsUnknownKindMissingTitleAndPagesWithoutSlug() {
        assertThatThrownBy(() -> svc.create("a@b.c", Map.of("kind", "popup", "title", "x")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> svc.create("a@b.c", Map.of("kind", "faq", "title", "  ")))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> svc.create("a@b.c", Map.of("kind", "page", "title", "Terms")))
                .hasMessageContaining("slug");
        assertThatThrownBy(() -> svc.create("a@b.c", Map.of("kind", "faq", "title", "Q", "locale", "xx")))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void validCreateWritesTheRowAndTheAuditTrail() {
        org.mockito.Mockito.when(jdbc.queryForList(anyString(), any(Object.class)))
                .thenReturn(List.of(Map.of("id", "x")));
        svc.create("ops@booqi.az", Map.of("kind", "faq", "title", "How do I pay?", "body", "At the salon."));
        verify(jdbc, org.mockito.Mockito.atLeastOnce()).update(anyString(), any(Object[].class));
    }
}

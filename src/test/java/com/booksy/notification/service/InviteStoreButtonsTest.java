package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class InviteStoreButtonsTest {

    private static EmailTemplateService service(Map<String, String> settings) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), anyString())).thenAnswer(inv -> {
            String v = settings.get((String) inv.getArgument(2));
            return v == null ? List.<String>of() : List.of(v);
        });
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setFallbackToSystemLocale(false);
        EmailTemplateService s = new EmailTemplateService(ms);
        s.setJdbc(jdbc);
        ReflectionTestUtils.setField(s, "siteUrl", "http://localhost:3000");
        ReflectionTestUtils.setField(s, "apiPublicUrl", "http://localhost:8090");
        ReflectionTestUtils.setField(s, "hubUrl", "http://localhost:5173");
        return s;
    }

    private static final String NOTE = "Android download link will be active";

    @Test
    void staffInviteLinksStraightToStoresWithNoteWhenNoOptin() {
        EmailTemplateService s = service(Map.of("app.ios_url", "https://apps.apple.com/biz",
                "app.android_url", "https://play.google.com/biz"));
        String html = s.renderStaffInvite("n@example.test", "Nigar", "Studio", null, "http://x/accept", 7).html();
        assertThat(html).contains("https://apps.apple.com/biz").contains("https://play.google.com/biz")
                .doesNotContain("android-test").contains(NOTE)
                .contains("<img src=\"http://localhost:5173/badges/app-store-badge-en.png\"")
                .contains("<img src=\"http://localhost:5173/badges/google-play-badge-az.png\"")
                .contains("height=\"40\"").contains("alt=\"Download on the App Store\"");
    }

    @Test
    void staffInviteUsesOptinAndDropsNoteWhenOptinSet() {
        EmailTemplateService s = service(Map.of("app.android_optin_url", "https://play.google.com/apps/testing/biz",
                "app.android_url", "https://play.google.com/biz"));
        String html = s.renderStaffInvite("n@example.test", "Nigar", "Studio", null, "http://x/accept", 7).html();
        assertThat(html).contains("https://play.google.com/apps/testing/biz").doesNotContain("https://play.google.com/biz\"")
                .doesNotContain(NOTE).doesNotContain("android-test");
    }

    @Test
    void clientInviteUsesCustomerLinks() {
        EmailTemplateService s = service(Map.of("app.customer_ios_url", "https://apps.apple.com/cust",
                "app.customer_android_optin_url", "https://play.google.com/apps/testing/cust",
                "app.android_optin_url", "https://play.google.com/apps/testing/biz"));
        String html = s.renderClientInvite("c@example.test", "Aysel", "Studio", null).html();
        assertThat(html).contains("https://apps.apple.com/cust").contains("https://play.google.com/apps/testing/cust")
                .doesNotContain("testing/biz").doesNotContain("android-test").doesNotContain(NOTE);
    }

    @Test
    void assistedInviteHasStoreButtons() {
        EmailTemplateService s = service(Map.of("app.ios_url", "https://apps.apple.com/biz",
                "app.android_url", "https://play.google.com/biz"));
        String html = s.renderAssistedSalonInvite("o@example.test", "Leyla", null, "Studio", "http://x/claim", 7, false).html();
        assertThat(html).contains("href=\"https://apps.apple.com/biz\"").contains("href=\"https://play.google.com/biz\"");
    }

    @Test
    void assistedReadyExistingHasSignInButtonAndStoreButtonsButNoPasswordLink() {
        EmailTemplateService s = service(Map.of("app.ios_url", "https://apps.apple.com/biz",
                "app.android_url", "https://play.google.com/biz"));
        var r = s.renderAssistedSalonReadyExisting("o@example.test", "Leyla", null, "Studio", "https://business.getbooqi.tech/login");
        assertThat(r.html()).contains("href=\"https://business.getbooqi.tech/login\"").contains("Salona daxil ol")
                .contains("href=\"https://apps.apple.com/biz\"").contains("href=\"https://play.google.com/biz\"")
                .doesNotContain("claim?token");
        assertThat(r.subject()).contains("Studio");
    }
}

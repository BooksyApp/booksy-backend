package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

/** LR-16: the salon onboarding email. */
class SalonOnboardingEmailTemplateTest {

    @Test
    void emailListsTheMissingStepsAndLinksToThePanel() {
        var ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        var r = new EmailTemplateService(ms).renderSalonOnboarding("owner@x.test", 7L, "Studio", true,
                List.of("services", "onlineBooking"));
        assertThat(r.subject()).isEqualTo("Studio is not bookable on booqi yet");
        assertThat(r.text()).contains("Add your services with prices").contains("Turn on online booking")
                .contains("https://business.getbooqi.tech/").doesNotContain("/manage");
    }

    @Test
    void panelLinkUsesTheSalonKeyNeverTheNumericId() {
        var ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        var svc = new EmailTemplateService(ms);
        var slugs = org.mockito.Mockito.mock(com.booksy.business.api.SalonSlugs.class);
        org.mockito.Mockito.when(slugs.panelKeyFor(7L))
                .thenReturn(java.util.Optional.of("studio_3f0c1d2e-0000-4000-8000-000000000007"));
        svc.setSalonSlugs(slugs);
        var r = svc.renderSalonOnboarding("owner@x.test", 7L, "Studio", false, List.of("services"));
        assertThat(r.text()).contains("https://business.getbooqi.tech/studio_3f0c1d2e-0000-4000-8000-000000000007/calendar")
                .doesNotContain("/7/");
    }

    @Test
    void azerbaijaniWelcomeIsInAzerbaijani() {
        var ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        assertThat(ms.getMessage("email.onboarding.welcome.subject", new Object[] {"Studio"},
                java.util.Locale.forLanguageTag("az"))).isEqualTo("booqi-yə xoş gəlmisiniz, Studio");
        assertThat(ms.getMessage("email.onboarding.step.hours", null, java.util.Locale.forLanguageTag("ru")))
                .isEqualTo("Укажите часы работы");
    }
}

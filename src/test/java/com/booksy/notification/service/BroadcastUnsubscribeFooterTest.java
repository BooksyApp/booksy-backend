package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

/** A promotional broadcast carries the signed unsubscribe link in text and in the footer. */
class BroadcastUnsubscribeFooterTest {

    @Test
    void linkIsInTheFooterAndTheText() {
        var ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        String url = "https://x.test/unsubscribe?t=abc.def";
        var s = new EmailTemplateService(ms);
        var r = s.renderPlain("someone@x.test", "News", "Hello there", url);
        assertThat(r.text()).contains(url);
        assertThat(r.html()).contains("href=\"" + url + "\"").contains("Unsubscribe from offers");
        assertThat(s.renderPlain("someone@x.test", "News", "Hello there").html()).doesNotContain("unsubscribe?t=");
    }
}

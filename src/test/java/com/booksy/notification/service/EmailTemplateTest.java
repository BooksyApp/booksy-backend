package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EmailTemplateTest {

    @Test
    void aLinkOnItsOwnLineBecomesAButtonAndTextIsEscaped() {
        String html = EmailTemplate.html("Reset your booqi password",
                "Hi <Ana>,\n\nUse this link:\nhttp://localhost:3000/reset-password?token=abc\n\nThe link works once.");
        assertThat(html).contains(">Set a new password</a>");
        assertThat(html).contains("href=\"http://localhost:3000/reset-password?token=abc\"");
        assertThat(html).contains("Hi &lt;Ana&gt;,");
        assertThat(html).doesNotContain("<Ana>");
    }

    @Test
    void kindPicksTheIllustrationAndEyebrow() {
        assertThat(EmailTemplate.kindOf("Reset your booqi password", "")).isEqualTo(EmailTemplate.Kind.RESET);
        assertThat(EmailTemplate.kindOf("QA Salon invited you to booqi", "")).isEqualTo(EmailTemplate.Kind.INVITE);
        assertThat(EmailTemplate.kindOf("Booking Confirmed - Cut", "")).isEqualTo(EmailTemplate.Kind.BOOKING);
        assertThat(EmailTemplate.kindOf("Booking Cancelled - Cut", "")).isEqualTo(EmailTemplate.Kind.CANCELLED);
        assertThat(EmailTemplate.kindOf("Reminder: Cut tomorrow", "")).isEqualTo(EmailTemplate.Kind.REMINDER);
        assertThat(EmailTemplate.html("Booking Confirmed", "Hi")).contains("cid:" + EmailTemplate.HERO_CID);
    }

    @Test
    void preferencesLinkStaysSmall() {
        String html = EmailTemplate.html("Offer", "10% off\n\n—\nTo stop these emails: http://localhost:3000/profile");
        assertThat(html).doesNotContain(">Open</a>");
        assertThat(html).contains("<a href=\"http://localhost:3000/profile\"");
    }
}

package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.booksy.notification.email.EmailEnvelope;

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
    void theLogoIsAHostedPngOnTheSite() {
        assertThat(EmailTemplate.html("Booking Confirmed", "Hi", "http://localhost:3000/"))
                .contains("src=\"http://localhost:3000/brand/email-logo.png\"")
                .doesNotContain("cid:");
    }

    @Test
    void preferencesLinkGoesToTheFooterNotAButton() {
        String html = EmailTemplate.html("Offer", "10% off\n\n—\nTo stop these emails: http://localhost:3000/profile");
        assertThat(html).doesNotContain(">Open</a>");
        assertThat(html).contains("<a href=\"http://localhost:3000/profile\"");
    }

    @Test
    void envelopeRoundTripsTextHtmlAndCalendar() {
        String packed = EmailEnvelope.pack("Hi", "<p>Hi</p>", "BEGIN:VCALENDAR");
        EmailEnvelope e = EmailEnvelope.unpack(packed);
        assertThat(e.text()).isEqualTo("Hi");
        assertThat(e.html()).isEqualTo("<p>Hi</p>");
        assertThat(e.ics()).isEqualTo("BEGIN:VCALENDAR");
        assertThat(EmailEnvelope.unpack("plain only").html()).isNull();
    }
}

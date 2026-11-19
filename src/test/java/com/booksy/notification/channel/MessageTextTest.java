package com.booksy.notification.channel;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MessageTextTest {

    @Test
    void latinTextIsGsm7WithOneSegmentUpTo160() {
        var a = MessageText.analyse("a".repeat(160));
        assertThat(a.encoding()).isEqualTo("GSM7");
        assertThat(a.segments()).isEqualTo(1);
        assertThat(MessageText.analyse("a".repeat(161)).segments()).isEqualTo(2);
        assertThat(MessageText.analyse("a".repeat(306)).segments()).isEqualTo(2);
        assertThat(MessageText.analyse("a".repeat(307)).segments()).isEqualTo(3);
    }

    @Test
    void azerbaijaniLettersForceUcs2AndSeventyCharacterSegments() {
        var a = MessageText.analyse("Salam Aysel, sabah saat 14:30 üçün qeydiyyatınız var. ə");
        assertThat(a.encoding()).isEqualTo("UCS2");
        assertThat(MessageText.analyse("ə".repeat(70)).segments()).isEqualTo(1);
        assertThat(MessageText.analyse("ə".repeat(71)).segments()).isEqualTo(2);
        assertThat(MessageText.analyse("ə".repeat(134)).segments()).isEqualTo(2);
        assertThat(MessageText.analyse("ə".repeat(135)).segments()).isEqualTo(3);
    }

    @Test
    void extensionCharactersCostTwoAndEmptyIsZero() {
        assertThat(MessageText.analyse("{".repeat(80)).units()).isEqualTo(160);
        assertThat(MessageText.analyse("{".repeat(81)).segments()).isEqualTo(2);
        assertThat(MessageText.analyse("").segments()).isZero();
        assertThat(MessageText.analyse(null).segments()).isZero();
    }

    @Test
    void phonesAndStopWordsAndOrder() {
        assertThat(Phones.digits("050 123 45 67")).isEqualTo("994501234567");
        assertThat(Phones.digits("+994 50 123 45 67")).isEqualTo("994501234567");
        assertThat(Phones.digits("12")).isNull();
        assertThat(SmsGateway.isStop(" stop. ")).isTrue();
        assertThat(SmsGateway.isStop("STOP please")).isFalse();
        assertThat(SmsGateway.isStart("Başla")).isTrue();
        assertThat(ReminderRouter.parseOrder("sms, email,sms,bogus")).containsExactly("sms", "email");
        assertThat(ReminderRouter.parseOrder("")).containsExactly("push", "whatsapp", "sms", "email");
        assertThat(HttpSmsProvider.validUrl("https://sms.example.az/api/send")).isTrue();
        assertThat(HttpSmsProvider.validUrl("http://sms.example.az")).isFalse();
        assertThat(HttpSmsProvider.validUrl("https://10.0.0.5/x")).isFalse();
        assertThat(HttpSmsProvider.validUrl("https://localhost/x")).isFalse();
        assertThat(MessageTemplates.render("en", MessageTemplates.sampleParams("en"))).contains("Anna").doesNotContain("{{");
    }
}

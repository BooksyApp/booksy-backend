package com.booksy.notification.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

/** A FROM / RANGE price in an email is a minimum or a range, never one exact figure. */
class EmailPriceTextTest {

    private EmailTemplateService s;

    @BeforeEach
    void setUp() {
        var ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setFallbackToSystemLocale(false);
        s = new EmailTemplateService(ms);
    }

    private String t(String price, String type, String max, String lang) {
        return s.priceText(new BigDecimal(price), type, max == null ? null : new BigDecimal(max), "AZN", lang);
    }

    @Test
    void fixed() {
        assertThat(t("30", "FIXED", null, "az")).isEqualTo("30 ₼");
        assertThat(t("30", null, null, "en")).isEqualTo("30 ₼");
    }

    @Test
    void free() {
        assertThat(t("0", "FIXED", null, "az")).isEqualTo("Pulsuz");
        assertThat(t("0", "FIXED", null, "en")).isEqualTo("Free");
        assertThat(t("0", "FIXED", null, "ru")).isEqualTo("Бесплатно");
    }

    @Test
    void from() {
        assertThat(t("30", "FROM", null, "az")).isEqualTo("ən azı 30 ₼");
        assertThat(t("30", "FROM", null, "en")).isEqualTo("from 30 ₼");
        assertThat(t("30", "FROM", null, "ru")).isEqualTo("от 30 ₼");
    }

    @Test
    void range() {
        assertThat(t("30", "RANGE", "50", "az")).isEqualTo("30–50 ₼");
        assertThat(t("30", "RANGE", "50", "ru")).isEqualTo("30–50 ₼");
        assertThat(t("30.5", "RANGE", "50", "en")).isEqualTo("30.50–50 ₼");
        // a range without a usable upper end is still not an exact price
        assertThat(t("30", "RANGE", null, "en")).isEqualTo("from 30 ₼");
    }
}

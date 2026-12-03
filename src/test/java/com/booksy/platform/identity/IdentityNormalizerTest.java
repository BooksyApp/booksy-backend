package com.booksy.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class IdentityNormalizerTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "0501234567", "050 123 45 67", "050-123-45-67", "(050) 123 45 67",
            "501234567", "994501234567", "+994501234567", "+994 50 123 45 67", "+994 (50) 123-45-67",
            "00994501234567", " 0501234567 "})
    void azNumbersCollapseToOneForm(String raw) {
        assertThat(IdentityNormalizer.phone(raw)).isEqualTo("+994501234567");
    }

    @ParameterizedTest
    @ValueSource(strings = {"050", "051", "055", "070", "077", "099"})
    void everyAzMobilePrefix(String prefix) {
        String national = prefix + "7654321";
        String expected = "+994" + national.substring(1);
        assertThat(IdentityNormalizer.phone(national)).isEqualTo(expected);
        assertThat(IdentityNormalizer.phone(national.substring(1))).isEqualTo(expected);
        assertThat(IdentityNormalizer.phone("994" + national.substring(1))).isEqualTo(expected);
        assertThat(IdentityNormalizer.phone("+994" + national.substring(1))).isEqualTo(expected);
        assertThat(IdentityNormalizer.phone(prefix + " 765 43 21")).isEqualTo(expected);
    }

    @Test
    void otherInternationalNumbersKeepTheirCountryCode() {
        assertThat(IdentityNormalizer.phone("+48 601 234 567")).isEqualTo("+48601234567");
        assertThat(IdentityNormalizer.phone("0048601234567")).isEqualTo("+48601234567");
        assertThat(IdentityNormalizer.phone("+1 (415) 555-0132")).isEqualTo("+14155550132");
    }

    @Test
    void blankAndGarbageAreNull() {
        assertThat(IdentityNormalizer.phone(null)).isNull();
        assertThat(IdentityNormalizer.phone("  ")).isNull();
        assertThat(IdentityNormalizer.phone("n/a")).isNull();
    }

    @Test
    void emailIsTrimmedAndLowerCased() {
        assertThat(IdentityNormalizer.email("  Ali@Example.COM ")).isEqualTo("ali@example.com");
        assertThat(IdentityNormalizer.email("  ")).isNull();
        assertThat(IdentityNormalizer.email(null)).isNull();
    }

    @Test
    void conflictsCarryStableCodes() {
        assertThat(IdentityNormalizer.emailTaken().getCode()).isEqualTo("EMAIL_TAKEN");
        assertThat(IdentityNormalizer.phoneTaken().getCode()).isEqualTo("PHONE_TAKEN");
        assertThat(IdentityNormalizer.phoneTaken().getStatusCode().value()).isEqualTo(409);
    }
}

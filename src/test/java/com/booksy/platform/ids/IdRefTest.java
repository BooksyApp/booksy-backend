package com.booksy.platform.ids;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.booksy.platform.ids.api.IdRef;

class IdRefTest {

    @Test
    @DisplayName("plain numbers and canonical UUIDs (any case) parse")
    void validForms() {
        assertThat(IdRef.parse("42").numeric()).isEqualTo(42L);
        UUID u = UUID.fromString("3f2b1c4d-0000-4a5b-8c9d-0123456789ab");
        assertThat(IdRef.parse("3F2B1C4D-0000-4A5B-8C9D-0123456789AB").uuid()).isEqualTo(u);
        assertThat(IdRef.parse(u.toString()).isUuid()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " 42", "+42", "-42", "0x2A", "#2A", "42abc", "1e3", "1-2-3-4-5",
        "3f2b1c4d00004a5b8c9d0123456789ab", "3f2b1c4d-0000-4a5b-8c9d-0123456789ab0", "9999999999999999999",
        "abc", "42;x"})
    @DisplayName("everything else — including what Spring's Long/UUID conversion would accept — is not an id")
    void invalidForms(String raw) {
        assertThat(IdRef.parse(raw)).isNull();
    }
}

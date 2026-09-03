package com.booksy.platform.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #23: the app must refuse to start on the committed default secret outside dev/test. */
class JwtSecretGuardTest {

    private JwtSecretGuard guard(String secret, String... profiles) {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles(profiles);
        JwtSecretGuard g = new JwtSecretGuard(env);
        ReflectionTestUtils.setField(g, "jwtSecret", secret);
        return g;
    }

    @Test
    @DisplayName("built-in default with no profile → startup fails")
    void defaultInProdFails() {
        assertThatThrownBy(() -> guard(JwtSecretGuard.BUILT_IN_DEFAULT).verify())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("blank secret → startup fails")
    void blankFails() {
        assertThatThrownBy(() -> guard("  ").verify()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("built-in default under the 'test' profile → allowed (warns)")
    void defaultInTestOk() {
        assertThatCode(() -> guard(JwtSecretGuard.BUILT_IN_DEFAULT, "test").verify()).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a real 32+ char secret with no profile → allowed")
    void realSecretOk() {
        assertThatCode(() -> guard("a-genuinely-private-secret-value-over-32-chars").verify())
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a too-short custom secret with no profile → startup fails")
    void shortSecretFails() {
        assertThatThrownBy(() -> guard("too-short").verify()).isInstanceOf(IllegalStateException.class);
    }
}

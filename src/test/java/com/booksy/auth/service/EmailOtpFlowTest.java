package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.auth.dto.AuthResponse;
import com.booksy.auth.dto.LoginRequest;
import com.booksy.auth.dto.RegisterRequest;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.web.CodedStatusException;

/**
 * Email OTP against a real Postgres (V418): sign-up → code → verify → tokens, unverified login,
 * wrong-code lockout, expiry, resend cooldown and hourly cap, ghost rows, password reset by code.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "auth.require-email-verified=true",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class EmailOtpFlowTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @MockBean PlatformMessageApi messages;
    @Autowired AuthService auth;
    @Autowired PasswordResetService passwordReset;
    @Autowired EmailOtpService otp;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void freshClock() {
        otp.setClock(Clock.systemDefaultZone());
        reset(messages);
    }

    @AfterEach
    void restoreClock() {
        otp.setClock(Clock.systemDefaultZone());
    }

    private static String email() {
        return "otp-" + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
    }

    private void advance(Duration d) {
        otp.setClock(Clock.offset(otp.getClock(), d));
    }

    private String lastCode(String email, String purpose) {
        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(messages, org.mockito.Mockito.atLeastOnce()).sendEmailCode(eq(email), code.capture(), eq(purpose), anyLong());
        return code.getValue();
    }

    private Object signUpCustomer(String email) {
        return auth.signUp(new RegisterRequest(null, null, email, "password1", null, "CUSTOMER", null), "10.0.0.1");
    }

    private static String code(Throwable t) {
        return ((CodedStatusException) t).getCode();
    }

    @Test
    void signUpSendsCodeInsteadOfTokensAndVerifySignsIn() {
        String email = email();
        Object res = signUpCustomer(email);

        assertThat(res).isInstanceOf(Map.class);
        assertThat(((Map<?, ?>) res).get("verificationRequired")).isEqualTo(true);
        assertThat(jdbc.queryForObject("SELECT email_verified FROM users WHERE email = ?", Boolean.class, email)).isFalse();
        String code = lastCode(email, "SIGNUP_VERIFY");
        assertThat(code).matches("\\d{6}");
        // only a hash is stored
        assertThat(jdbc.queryForObject("SELECT code_hash FROM email_otp_codes WHERE email = ?", String.class, email))
                .hasSize(64).doesNotContain(code);

        AuthResponse tokens = auth.verifyEmail(email, code, "web");
        assertThat(tokens.accessToken()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT email_verified FROM users WHERE email = ?", Boolean.class, email)).isTrue();

        // used once
        assertThatThrownBy(() -> auth.verifyEmail(email, code, "web")).satisfies(t -> assertThat(code(t)).isEqualTo("OTP_EXPIRED"));
        // and now the password works
        assertThat(auth.login(new LoginRequest(email, "password1", "web")).accessToken()).isNotBlank();
    }

    @Test
    void unverifiedLoginIsRefusedWithCodeAndSendsANewOne() {
        String email = email();
        signUpCustomer(email);
        advance(Duration.ofSeconds(61));   // past the sign-up code's cooldown
        reset(messages);

        assertThatThrownBy(() -> auth.login(new LoginRequest(email, "password1", "web")))
                .isInstanceOf(CodedStatusException.class)
                .satisfies(t -> assertThat(code(t)).isEqualTo("EMAIL_NOT_VERIFIED"));
        String code = lastCode(email, "SIGNUP_VERIFY");
        assertThat(auth.verifyEmail(email, code, "web").accessToken()).isNotBlank();
    }

    @Test
    void wrongPasswordOnUnverifiedAccountStaysA401() {
        String email = email();
        signUpCustomer(email);
        assertThatThrownBy(() -> auth.login(new LoginRequest(email, "wrong-pass", "web")))
                .hasMessageContaining("401");
    }

    @Test
    void fiveWrongCodesKillTheCode() {
        String email = email();
        signUpCustomer(email);
        String right = lastCode(email, "SIGNUP_VERIFY");
        String wrong = right.equals("000000") ? "111111" : "000000";

        for (int i = 1; i <= 4; i++) {
            int left = 5 - i;
            assertThatThrownBy(() -> auth.verifyEmail(email, wrong, "web"))
                    .satisfies(t -> {
                        assertThat(code(t)).isEqualTo("OTP_INVALID");
                        assertThat(((CodedStatusException) t).getExtras()).containsEntry("attemptsLeft", left);
                    });
        }
        assertThatThrownBy(() -> auth.verifyEmail(email, wrong, "web"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("OTP_TOO_MANY_ATTEMPTS"));
        // even the right code is refused now
        assertThatThrownBy(() -> auth.verifyEmail(email, right, "web"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("OTP_TOO_MANY_ATTEMPTS"));
        assertThat(jdbc.queryForObject("SELECT attempts FROM email_otp_codes WHERE email = ?", Integer.class, email))
                .isEqualTo(5);

        // a new code after the cooldown works
        advance(Duration.ofSeconds(61));
        reset(messages);
        assertThat(auth.resendVerification(email, "10.0.0.1").sent()).isTrue();
        assertThat(auth.verifyEmail(email, lastCode(email, "SIGNUP_VERIFY"), "web").accessToken()).isNotBlank();
    }

    @Test
    void codeExpiresAfterTenMinutes() {
        String email = email();
        signUpCustomer(email);
        String code = lastCode(email, "SIGNUP_VERIFY");
        advance(Duration.ofMinutes(10).plusSeconds(1));
        assertThatThrownBy(() -> auth.verifyEmail(email, code, "web"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("OTP_EXPIRED"));
    }

    @Test
    void resendHasCooldownAndHourlyCap() {
        String email = email();
        signUpCustomer(email);   // send #1

        EmailOtpService.Issue tooSoon = auth.resendVerification(email, "10.0.0.2");
        assertThat(tooSoon.throttled()).isTrue();
        assertThat(tooSoon.limit()).isEqualTo("COOLDOWN");
        assertThat(tooSoon.retryAfterSeconds()).isBetween(1L, 60L);

        for (int i = 2; i <= 5; i++) {
            advance(Duration.ofSeconds(61));
            assertThat(auth.resendVerification(email, "10.0.0.2").sent()).isTrue();
        }
        advance(Duration.ofSeconds(61));
        EmailOtpService.Issue capped = auth.resendVerification(email, "10.0.0.2");
        assertThat(capped.throttled()).isTrue();
        assertThat(capped.limit()).isEqualTo("HOURLY_EMAIL");

        // the previous code was retired by each new one: only the newest verifies
        advance(Duration.ofSeconds(1));
        assertThat(auth.verifyEmail(email, lastCode(email, "SIGNUP_VERIFY"), "web").accessToken()).isNotBlank();
    }

    @Test
    void unknownAddressGetsTheSameAnswerButNoEmail() {
        String email = email();
        EmailOtpService.Issue first = auth.resendVerification(email, "10.0.0.3");
        assertThat(first.sent()).isTrue();
        assertThat(auth.resendVerification(email, "10.0.0.3").limit()).isEqualTo("COOLDOWN");
        verify(messages, never()).sendEmailCode(any(), any(), any(), anyLong());
        assertThatThrownBy(() -> auth.verifyEmail(email, "123456", "web"))
                .satisfies(t -> assertThat(code(t)).isIn("OTP_INVALID"));
    }

    @Test
    void passwordResetByCode() {
        String email = email();
        signUpCustomer(email);
        auth.verifyEmail(email, lastCode(email, "SIGNUP_VERIFY"), "web");

        assertThat(passwordReset.requestCode(email, "10.0.0.4").sent()).isTrue();
        String code = lastCode(email, "PASSWORD_RESET");
        passwordReset.resetWithCode(email, code, "brandNew99");

        assertThat(auth.login(new LoginRequest(email, "brandNew99", "web")).accessToken()).isNotBlank();
        assertThatThrownBy(() -> passwordReset.resetWithCode(email, code, "another99"))
                .satisfies(t -> assertThat(code(t)).isEqualTo("OTP_EXPIRED"));
    }

    @Test
    void businessOwnerSignUpAlsoNeedsTheCodeAndAppIsGated() {
        String email = email();
        Object res = auth.signUp(new RegisterRequest("Aysel", "M", email, "password1", null, "BUSINESS_OWNER", "Salon"),
                "10.0.0.5");
        assertThat(((Map<?, ?>) res).get("verificationRequired")).isEqualTo(true);
        String code = lastCode(email, "SIGNUP_VERIFY");
        // the customer app cannot sign a business account in, but the address is now proven
        assertThatThrownBy(() -> auth.verifyEmail(email, code, "web")).hasMessageContaining("ACCOUNT_IS_BUSINESS");
        assertThat(jdbc.queryForObject("SELECT email_verified FROM users WHERE email = ?", Boolean.class, email)).isTrue();
        assertThat(auth.login(new LoginRequest(email, "password1", "hub")).businessId()).isNotNull();
    }
}

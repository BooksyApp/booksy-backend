package com.booksy.booking.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** The receptionist with a scripted model: salon-only data, no booking without confirmation, handoff, rate limit. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class AiReceptionistIT {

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

    static final long SALON = 9290L;
    static final long OTHER = 9291L;

    @Autowired JdbcTemplate jdbc;
    @Autowired AiReceptionistService service;
    @MockBean AnthropicLlmProvider llm;

    long ownService;
    long otherService;

    @BeforeEach
    void setUp() {
        for (long b : new long[] {SALON, OTHER}) {
            jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon " + b + "', 'ACTIVE') ON CONFLICT (id) DO NOTHING", b);
        }
        jdbc.update("DELETE FROM ai_proposals");
        jdbc.update("DELETE FROM services WHERE business_id IN (?, ?)", SALON, OTHER);
        ownService = jdbc.queryForObject("INSERT INTO services (business_id, name, duration, price) VALUES (?, 'Haircut', 45, 30.00) RETURNING id", Long.class, SALON);
        otherService = jdbc.queryForObject("INSERT INTO services (business_id, name, duration, price) VALUES (?, 'Secret', 30, 99.00) RETURNING id", Long.class, OTHER);
        jdbc.update("DELETE FROM business_notification_settings WHERE business_id = ?", SALON);
        jdbc.update("INSERT INTO business_notification_settings (business_id, ai_receptionist_enabled) VALUES (?, TRUE)", SALON);
        jdbc.update("UPDATE platform_settings SET value = 'true' WHERE key = 'ai.enabled'");
        when(llm.configured()).thenReturn(true);
        when(llm.id()).thenReturn("fake");
    }

    private static LlmProvider.Turn tools(String id, String name, Map<String, Object> input) {
        return new LlmProvider.Turn("", List.of(new LlmProvider.ToolCall(id, name, input)),
                List.of(Map.of("type", "tool_use", "id", id, "name", name, "input", input)));
    }

    private static LlmProvider.Turn text(String t) {
        return new LlmProvider.Turn(t, List.of(), List.of(Map.of("type", "text", "text", t)));
    }

    private static List<Map<String, String>> ask(String q) {
        return List.of(Map.of("role", "user", "content", q));
    }

    @Test
    void hiddenUnlessKeyPlatformSwitchAndSalonToggleAreAllOn() {
        assertThat(service.available(SALON)).isTrue();
        assertThat(service.available(OTHER)).isFalse();   // salon toggle never set
        when(llm.configured()).thenReturn(false);
        assertThat(service.available(SALON)).isFalse();   // no key
        when(llm.configured()).thenReturn(true);
        jdbc.update("UPDATE platform_settings SET value = 'false' WHERE key = 'ai.enabled'");
        assertThat(service.available(SALON)).isFalse();   // platform switch
        assertThatThrownBy(() -> service.chat("a@x.test", SALON, ask("hi"))).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void answersFromTheSalonsOwnServicesOnly() {
        List<String> seenToolResults = new ArrayList<>();
        when(llm.complete(anyString(), anyList(), anyList())).thenAnswer(inv -> {
            List<Map<String, Object>> conv = inv.getArgument(1);
            Map<String, Object> last = conv.get(conv.size() - 1);
            if (last.get("content") instanceof List<?> blocks && !blocks.isEmpty() && blocks.get(0) instanceof Map<?, ?> m
                    && "tool_result".equals(m.get("type"))) {
                seenToolResults.add(String.valueOf(m.get("content")));
                return text("Haircut is 30 AZN");
            }
            return tools("t1", "list_services", Map.of());
        });
        var r = service.chat("a@x.test", SALON, ask("How much is a haircut?"));
        assertThat(r.reply()).contains("30");
        assertThat(seenToolResults).hasSize(1);
        assertThat(seenToolResults.get(0)).contains("Haircut").doesNotContain("Secret").doesNotContain("99");
        assertThat(r.proposal()).isNull();
        assertThat(r.handoff()).isFalse();
    }

    @Test
    void anotherSalonsServiceCannotBeProposedAndNothingIsBooked() {
        List<String> results = new ArrayList<>();
        when(llm.complete(anyString(), anyList(), anyList())).thenAnswer(inv -> {
            List<Map<String, Object>> conv = inv.getArgument(1);
            Map<String, Object> last = conv.get(conv.size() - 1);
            if (last.get("content") instanceof List<?> blocks && blocks.get(0) instanceof Map<?, ?> m) {
                results.add(String.valueOf(m.get("content")));
                return text("Sorry, I cannot book that.");
            }
            return tools("t1", "propose_booking", Map.of("serviceId", otherService, "date", "2030-01-02", "time", "10:00"));
        });
        var r = service.chat("a@x.test", SALON, ask("Book the secret one"));
        assertThat(results.get(0)).contains("error");
        assertThat(r.proposal()).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_proposals", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM appointments WHERE business_id = ?", Integer.class, SALON)).isZero();
    }

    @Test
    void uncertaintyHandsOverToTheSalonAndAModelFailureDoes() {
        when(llm.complete(anyString(), anyList(), anyList())).thenAnswer(inv -> {
            List<Map<String, Object>> conv = inv.getArgument(1);
            return conv.get(conv.size() - 1).get("content") instanceof List<?> ? text("I will pass you to the team.")
                    : tools("t1", "handoff_to_human", Map.of("reason", "medical question"));
        });
        assertThat(service.chat("b@x.test", SALON, ask("Is this safe in pregnancy?")).handoff()).isTrue();

        org.mockito.Mockito.doThrow(new LlmProvider.LlmException("down")).when(llm).complete(anyString(), anyList(), anyList());
        var r = service.chat("c@x.test", SALON, ask("hello"));
        assertThat(r.handoff()).isTrue();
        assertThat(r.reply()).isNotBlank();
    }

    @Test
    void confirmIsForTheProposedCustomerOnlyAndExpires() {
        jdbc.update("INSERT INTO ai_proposals (token, business_id, email, action, payload, summary, expires_at) VALUES "
                + "('tok1', ?, 'owner@x.test', 'BOOK', '{}', 's', NOW() + INTERVAL '10 minutes')", SALON);
        assertThatThrownBy(() -> service.confirm("someone-else@x.test", SALON, "tok1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        assertThatThrownBy(() -> service.confirm("owner@x.test", OTHER, "tok1"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
        jdbc.update("INSERT INTO ai_proposals (token, business_id, email, action, payload, summary, expires_at) VALUES "
                + "('tok2', ?, 'owner@x.test', 'BOOK', '{}', 's', NOW() - INTERVAL '1 minute')", SALON);
        assertThatThrownBy(() -> service.confirm("owner@x.test", SALON, "tok2"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(410));
        // Nothing consumed by the refused attempts.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_proposals WHERE consumed_at IS NOT NULL", Integer.class)).isZero();
    }

    @Test
    void aVisitorIsRateLimited() {
        when(llm.complete(anyString(), anyList(), anyList())).thenReturn(text("ok"));
        for (int i = 0; i < AiReceptionistService.PER_VISITOR; i++) service.chat("spam@x.test", SALON, ask("hi " + i));
        assertThatThrownBy(() -> service.chat("spam@x.test", SALON, ask("one more")))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getStatusCode().value()).isEqualTo(429));
        // another visitor is unaffected
        assertThat(service.chat("calm@x.test", SALON, ask("hi")).reply()).isEqualTo("ok");
    }
}

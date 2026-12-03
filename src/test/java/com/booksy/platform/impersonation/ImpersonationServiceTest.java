package com.booksy.platform.impersonation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.api.AccessTokenApi;

/** A-01: the one-time code is single-use, expires in 60 s, and never opens an admin. */
class ImpersonationServiceTest {

    /** Same contract as the SQL store: consume succeeds once, and only before expiry. */
    static final class MemoryStore implements ImpersonationCodeStore {
        record Row(long userId, Long businessId, String actor, Instant expires, boolean[] used) {}
        final Map<String, Row> rows = new HashMap<>();

        @Override
        public void save(String h, long userId, Long businessId, String actor, String reason, Instant expiresAt) {
            rows.put(h, new Row(userId, businessId, actor, expiresAt, new boolean[] {false}));
        }

        @Override
        public synchronized Optional<Claim> consume(String h, Instant now) {
            Row r = rows.get(h);
            if (r == null || r.used()[0] || !r.expires().isAfter(now)) return Optional.empty();
            r.used()[0] = true;
            return Optional.of(new Claim(r.userId(), r.businessId(), r.actor()));
        }
    }

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-16T10:00:00Z");
        @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private final MemoryStore store = new MemoryStore();
    private final MutableClock clock = new MutableClock();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AccessTokenApi tokens = mock(AccessTokenApi.class);
    private final List<String> audit = new ArrayList<>();
    private final ImpersonationService service = new ImpersonationService(
            store, tokens, jdbc, (a, action, t, id, d) -> audit.add(action), clock, "https://hub.test/");

    private void owner(long id, String role) {
        when(jdbc.queryForList(anyString(), eq(id))).thenReturn(
                List.of(Map.of("id", id, "email", "o" + id + "@qa.test", "role", role)));
        when(jdbc.queryForObject(anyString(), eq(String.class), eq(id))).thenReturn("o" + id + "@qa.test");
        when(tokens.issueFor(org.mockito.ArgumentMatchers.eq("o" + id + "@qa.test"), org.mockito.ArgumentMatchers.any())).thenReturn(
                new AccessTokenApi.IssuedToken("jwt-" + id, "o" + id + "@qa.test", role, id, 5L));
    }

    @Test
    void codeWorksOnceThenIsRejected() {
        owner(1L, "BUSINESS_OWNER");
        Map<String, Object> issued = service.codeForUser("ops@booqi", 1L, "QA test hand-off");
        String code = (String) issued.get("code");
        assertThat(issued.get("url")).isEqualTo("https://hub.test/impersonate?code=" + code);
        assertThat(issued.get("expiresInSeconds")).isEqualTo(60L);
        assertThat(audit).containsExactly("user.impersonate");
        // the store never sees the code itself
        assertThat(store.rows).doesNotContainKey(code);

        Map<String, Object> session = service.exchange(code);
        assertThat(session.get("accessToken")).isEqualTo("jwt-1");
        assertThat(session.get("impersonatedBy")).isEqualTo("booqi ops");
        assertThat(session).doesNotContainKey("refreshToken");

        assertThatThrownBy(() -> service.exchange(code))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void codeExpiresAfterSixtySeconds() {
        owner(2L, "BUSINESS_OWNER");
        String code = (String) service.codeForUser("ops@booqi", 2L, "QA test hand-off").get("code");
        clock.now = clock.now.plus(Duration.ofSeconds(61));
        assertThatThrownBy(() -> service.exchange(code))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void unknownCodeAndAdminTargetsAreRejected() {
        assertThatThrownBy(() -> service.exchange("not-a-code")).hasMessageContaining("400");
        assertThatThrownBy(() -> service.exchange(null)).hasMessageContaining("400");
        owner(3L, "ADMIN");
        assertThatThrownBy(() -> service.codeForUser("ops@booqi", 3L, "QA test hand-off"))
                .hasMessageContaining("403");
        owner(4L, "BUSINESS_OWNER");
        assertThatThrownBy(() -> service.codeForUser("ops@booqi", 4L, "no"))
                .hasMessageContaining("400");
    }
}

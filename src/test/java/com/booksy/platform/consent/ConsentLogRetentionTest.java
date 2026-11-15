package com.booksy.platform.consent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** SEC-20: consent proof keeps the record but not the IP/browser forever. */
class ConsentLogRetentionTest {

    @Test
    void oldIpsAndAgentsAreBlanked() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(contains("SET ip = NULL, user_agent = NULL"), eq(1095))).thenReturn(3);
        ConsentLogService svc = new ConsentLogService(jdbc);
        assertThat(svc.purgeOlderThan(1095)).isEqualTo(3);
        verify(jdbc).update(contains("created_at < NOW() - make_interval(days => ?)"), eq(1095));
    }

    @Test
    void zeroMeansKeep() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        assertThat(new ConsentLogService(jdbc).purgeOlderThan(0)).isZero();
        verifyNoInteractions(jdbc);
    }
}

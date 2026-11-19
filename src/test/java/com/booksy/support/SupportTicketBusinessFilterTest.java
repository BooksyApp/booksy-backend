package com.booksy.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.support.repository.SupportTicketRepository;

/** The admin salon drawer lists only that salon's tickets. */
class SupportTicketBusinessFilterTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final SupportTicketRepository repo = new SupportTicketRepository(jdbc);

    private String sqlSent() {
        return Mockito.mockingDetails(jdbc).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("query"))
                .map(i -> (String) i.getArguments()[0]).findFirst().orElseThrow();
    }

    private Object[] argsSent() {
        var inv = Mockito.mockingDetails(jdbc).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("query")).findFirst().orElseThrow();
        return inv.getRawArguments().length > 2 && inv.getRawArguments()[2] instanceof Object[] a ? a : new Object[0];
    }

    @Test
    void aBusinessFilterIsABoundParameterNotAConcatenatedId() {
        repo.search("", null, null, null, null, null, 42L);
        assertThat(sqlSent()).contains("AND t.business_id = ?").doesNotContain("42");
        assertThat(argsSent()).contains(42L);
    }

    @Test
    void withoutOneTheQueueIsUnchanged() {
        repo.search("", null, null, null, null, null);
        assertThat(sqlSent()).doesNotContain("AND t.business_id");
    }
}

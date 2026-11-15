package com.booksy.platform.consent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class ConsentLogServiceTest {

    @Test
    void recordsWhoWhatVersionAndSourceAndLowercasesTheEmail() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        new ConsentLogService(jdbc).record(7L, "A@B.test", null, "terms", true, null, "web_signup");
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(any(String.class), args.capture());
        Object[] a = args.getValue();
        assertThat(a[1]).isEqualTo("a@b.test");
        assertThat(a[3]).isEqualTo("terms");
        assertThat(a[4]).isEqualTo(true);
        // No version from the client: the wording currently in force is recorded.
        assertThat(a[5]).isEqualTo(ConsentLogService.CURRENT_TERMS_VERSION);
        assertThat(a[6]).isEqualTo("web_signup");
    }

    @Test
    void aFailedWriteNeverBreaksTheCaller() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(any(String.class), any(Object[].class))).thenThrow(new RuntimeException("db down"));
        new ConsentLogService(jdbc).record(1L, "x@y.test", null, "marketing_email", false, "v1", "web_profile");
    }
}

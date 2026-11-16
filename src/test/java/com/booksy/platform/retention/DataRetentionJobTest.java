package com.booksy.platform.retention;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DataRetentionJobTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    @Test
    void loopsUntilABatchComesBackShort() {
        when(jdbc.update(eq(DataRetentionJob.STRIP_BODIES), eq(14), eq(10))).thenReturn(10, 10, 3);
        when(jdbc.update(eq(DataRetentionJob.DELETE_IMPERSONATION_CODES), eq(7), eq(10))).thenReturn(0);

        new DataRetentionJob(jdbc, true, 14, 7, 10, 50).run();

        verify(jdbc, times(3)).update(DataRetentionJob.STRIP_BODIES, 14, 10);
        verify(jdbc, times(1)).update(DataRetentionJob.DELETE_IMPERSONATION_CODES, 7, 10);
    }

    @Test
    void stopsAtTheBatchCapPerRun() {
        when(jdbc.update(eq(DataRetentionJob.STRIP_BODIES), anyInt(), anyInt())).thenReturn(10);
        DataRetentionJob job = new DataRetentionJob(jdbc, true, 14, 7, 10, 4);

        assertThat(job.inBatches(DataRetentionJob.STRIP_BODIES, 14)).isEqualTo(40);
        verify(jdbc, times(4)).update(DataRetentionJob.STRIP_BODIES, 14, 10);
    }

    @Test
    void neverStripsBodiesTheRetryJobStillNeeds() {
        when(jdbc.update(anyString(), anyInt(), anyInt())).thenReturn(0);

        new DataRetentionJob(jdbc, true, 0, 0, 10, 5).run();

        verify(jdbc).update(DataRetentionJob.STRIP_BODIES, 2, 10);
        verify(jdbc).update(DataRetentionJob.DELETE_IMPERSONATION_CODES, 1, 10);
    }

    @Test
    void touchesOnlyTechnicalTables() {
        String all = DataRetentionJob.STRIP_BODIES + DataRetentionJob.DELETE_IMPERSONATION_CODES;
        assertThat(all).doesNotContain("appointments", "clients", "consent_log", "sales", "audit");
        assertThat(DataRetentionJob.STRIP_BODIES).startsWith("UPDATE notification_log SET body = NULL");
    }

    @Test
    void disabledDoesNothing() {
        new DataRetentionJob(jdbc, false, 14, 7, 10, 5).run();
        verify(jdbc, never()).update(anyString(), anyInt(), anyInt());
    }
}

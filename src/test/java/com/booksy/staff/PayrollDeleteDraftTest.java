package com.booksy.staff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.ExpenseApi;
import com.booksy.staff.rota.PayrollService;
import com.booksy.staff.rota.TimesheetService;

/** A draft pay run can be deleted; an approved or paid one cannot. No Docker needed. */
class PayrollDeleteDraftTest {

    private JdbcTemplate jdbc;
    private PayrollService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        svc = new PayrollService(jdbc, mock(TimesheetService.class), mock(ExpenseApi.class));
    }

    private void runWithStatus(String status) {
        Map<String, Object> run = new HashMap<>(Map.of("id", 9L, "status", status));
        when(jdbc.queryForMap(contains("FROM payroll_runs WHERE id = ?"), eq(9L), eq(3L))).thenReturn(run);
        when(jdbc.queryForList(contains("FROM payroll_lines l"), eq(9L))).thenReturn(List.of());
    }

    @Test
    void aDraftIsHardDeletedWithItsLinesAndAdvancesAreNotTouched() {
        runWithStatus("DRAFT");
        when(jdbc.update(contains("DELETE FROM payroll_runs"), eq(9L), eq(3L))).thenReturn(1);

        svc.deleteDraft(3L, 9L);

        verify(jdbc).update(contains("DELETE FROM payroll_lines"), eq(9L));
        verify(jdbc).update(contains("DELETE FROM payroll_runs"), eq(9L), eq(3L));
        // a draft settles nothing, so there is nothing to give back
        verify(jdbc, never()).update(contains("staff_advances"), org.mockito.ArgumentMatchers.<Object[]>any());
    }

    @Test
    void anApprovedOrPaidRunIsRefusedWith409AndTheAzerbaijaniMessage() {
        for (String status : List.of("APPROVED", "PAID")) {
            runWithStatus(status);
            assertThatThrownBy(() -> svc.deleteDraft(3L, 9L))
                    .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                        assertThat(e.getStatusCode().value()).isEqualTo(409);
                        assertThat(e.getReason()).isEqualTo("Yalnız qaralama silinə bilər");
                    });
        }
        verify(jdbc, never()).update(contains("DELETE FROM payroll_runs"), anyLong(), anyLong());
    }

    @Test
    void aRunApprovedBetweenTheReadAndTheDeleteIsStillRefused() {
        runWithStatus("DRAFT");
        when(jdbc.update(contains("DELETE FROM payroll_runs"), eq(9L), eq(3L))).thenReturn(0);
        assertThatThrownBy(() -> svc.deleteDraft(3L, 9L))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(409));
    }
}

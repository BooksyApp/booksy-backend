package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.booksy.booking.model.Appointment;

/**
 * #35: APPOINTMENT_SELECT omitted the deposit columns (deposit_amount / deposit_paid /
 * deposit_requested_at), so every booking read returned depositAmount=0 and
 * depositPaid=false — the manager app could never see a requested deposit. The row
 * mapper must populate all three from the widened SELECT, and every SELECT built from
 * APPOINTMENT_SELECT must include the columns.
 */
class BookingAppointmentDepositColumnsTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BookingAppointmentService svc = new BookingAppointmentService(jdbc, new com.booksy.platform.audit.AuditLogService(jdbc), new ConsentFormService(jdbc, null));

    /** The mapper reads every column of APPOINTMENT_SELECT — stub the non-deposit ones too. */
    private void stubBaseColumns(ResultSet rs) throws Exception {
        when(rs.getLong("id")).thenReturn(9L);
        when(rs.getLong("business_id")).thenReturn(8L);
        when(rs.getLong("staff_id")).thenReturn(3L);
        when(rs.getObject("client_id", Long.class)).thenReturn(5L);
        when(rs.getLong("service_id")).thenReturn(2L);
        when(rs.getDate("appointment_date")).thenReturn(java.sql.Date.valueOf("2026-09-05"));
        when(rs.getTime("start_time")).thenReturn(java.sql.Time.valueOf("10:00:00"));
        when(rs.getTime("end_time")).thenReturn(java.sql.Time.valueOf("11:00:00"));
        when(rs.getString("status")).thenReturn("CONFIRMED");
        when(rs.getString("payment_status")).thenReturn("PENDING");
        when(rs.getString("service_name")).thenReturn("QA Haircut");
        when(rs.getString("client_name")).thenReturn("QA Client");
        when(rs.getString("client_email")).thenReturn("qa@booksy-test.dev");
        when(rs.getString("client_phone")).thenReturn("+100000");
        when(rs.getBigDecimal("price")).thenReturn(new BigDecimal("100.00"));
    }

    @SuppressWarnings("unchecked")
    private Appointment mapWith(ResultSet rs) throws Exception {
        RowMapper<Appointment>[] holder = new RowMapper[1];
        // BookingAppointmentService uses the modern query(String, RowMapper, Object...) overload —
        // stub THAT one (varargs matcher matches any argument count), not the deprecated
        // query(String, Object[], RowMapper) signature.
        when(jdbc.query(ArgumentMatchers.contains("FROM appointments"),
                ArgumentMatchers.<RowMapper<Appointment>>any(),
                ArgumentMatchers.<Object[]>any()))
                .thenAnswer(inv -> {
                    holder[0] = (RowMapper<Appointment>) inv.getArgument(1);
                    return java.util.List.of();
                });
        svc.findById(9L);
        assertThat(holder[0]).as("row mapper captured").isNotNull();
        stubBaseColumns(rs);
        return holder[0].mapRow(rs, 0);
    }

    @Test
    void rowMapperReadsAllThreeDepositColumns() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getBigDecimal("deposit_amount")).thenReturn(new BigDecimal("15.00"));
        when(rs.getBoolean("deposit_paid")).thenReturn(true);
        Timestamp requested = Timestamp.valueOf("2026-09-05 10:30:00");
        when(rs.getTimestamp("deposit_requested_at")).thenReturn(requested);

        Appointment a = mapWith(rs);

        assertThat(a.getDepositAmount()).isEqualByComparingTo("15.00");
        assertThat(a.isDepositPaid()).isTrue();
        assertThat(a.getDepositRequestedAt()).isEqualTo(requested.toLocalDateTime());
    }

    @Test
    void nullDepositRequestedAtStaysNull() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getBigDecimal("deposit_amount")).thenReturn(BigDecimal.ZERO);
        when(rs.getBoolean("deposit_paid")).thenReturn(false);
        when(rs.getTimestamp("deposit_requested_at")).thenReturn(null);

        Appointment a = mapWith(rs);

        assertThat(a.getDepositAmount()).isEqualByComparingTo("0");
        assertThat(a.isDepositPaid()).isFalse();
        assertThat(a.getDepositRequestedAt()).isNull();
    }

    @Test
    void everyReadSelectsTheDepositColumns() {
        // The read used by GET /api/bookings/{id} (and every list) must now carry the columns.
        svc.findById(1L);
        org.mockito.Mockito.verify(jdbc).query(
                ArgumentMatchers.contains("deposit_amount, deposit_paid, deposit_requested_at"),
                ArgumentMatchers.<RowMapper<Appointment>>any(),
                ArgumentMatchers.<Object[]>any());
    }
}

package com.booksy.booking.service;

import com.booksy.booking.api.StaffAppointmentsApi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * #198: in-process implementation of {@link StaffAppointmentsApi}, replacing the dead
 * {@code http://booking-service:8084/...} call the staff module used to make.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StaffAppointmentsApiImpl implements StaffAppointmentsApi {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional
    public int cancelFutureAppointmentsForStaff(long businessId, long staffId) {
        int cancelled = jdbc.update(
                "UPDATE appointments SET status = 'CANCELLED', updated_at = NOW() " +
                "WHERE business_id = ? AND staff_id = ? " +
                "AND appointment_date >= CURRENT_DATE AND status <> 'CANCELLED'",
                businessId, staffId);
        if (cancelled > 0) {
            log.info("Cancelled {} future appointment(s) for deactivated staff {} (business {})",
                    cancelled, staffId, businessId);
        }
        return cancelled;
    }
}

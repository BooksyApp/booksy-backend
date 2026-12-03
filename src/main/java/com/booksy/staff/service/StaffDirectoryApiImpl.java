package com.booksy.staff.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.staff.api.TimeSpan;
import com.booksy.staff.dto.StaffDto;

/**
 * In-process implementation of {@link StaffDirectoryApi}, adapting {@link StaffService}
 * (which already assembles the working-hours maps) to the published shape.
 */
@Service
@RequiredArgsConstructor
public class StaffDirectoryApiImpl implements StaffDirectoryApi {

    private final StaffService staffService;
    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public Optional<StaffInfo> findStaff(long staffId) {
        try {
            return Optional.of(toInfo(staffService.getById(staffId)));
        } catch (ResponseStatusException notFound) {
            return Optional.empty();
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffInfo> activeStaff(long businessId) {
        // Hidden members are not part of the bookable pool.
        return staffService.getAllByBusiness(businessId).stream().map(StaffDirectoryApiImpl::toInfo)
                .filter(StaffInfo::visible).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<TimeSpan> shiftsOn(long staffId, LocalDate date) {
        if (jdbc == null || date == null) return List.of();
        return jdbc.query("SELECT start_time, end_time FROM shifts WHERE staff_id = ? AND shift_date = ? "
                        + "ORDER BY start_time",
                (rs, n) -> new TimeSpan(rs.getTime(1).toLocalTime(), rs.getTime(2).toLocalTime()), staffId, date);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TimeSpan> blocksOn(long staffId, LocalDate date) {
        if (jdbc == null || date == null) return List.of();
        return jdbc.query("SELECT b.start_time, b.end_time FROM recurring_blocks b JOIN staff s ON s.id = ? "
                        + "WHERE b.business_id = s.business_id AND (b.staff_id IS NULL OR b.staff_id = s.id) "
                        + "AND b.is_active AND b.day_of_week = ? AND b.valid_from <= ? "
                        + "AND (b.valid_to IS NULL OR b.valid_to >= ?) ORDER BY b.start_time",
                (rs, n) -> new TimeSpan(rs.getTime(1).toLocalTime(), rs.getTime(2).toLocalTime()),
                staffId, date.getDayOfWeek().getValue(), date, date);
    }

    private static StaffInfo toInfo(StaffDto d) {
        return new StaffInfo(d.id(), d.businessId(), d.name(), d.workingHoursStart(), d.workingHoursEnd(),
                !Boolean.FALSE.equals(d.visible()));
    }
}

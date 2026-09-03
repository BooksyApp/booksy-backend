package com.booksy.timeoff.service;

import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;
import com.booksy.timeoff.dto.TimeOffResponseDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

/**
 * In-process implementation of {@link TimeOffApi}, adapting {@link TimeOffService}.
 */
@Service
@RequiredArgsConstructor
public class TimeOffApiImpl implements TimeOffApi {

    private final TimeOffService timeOffService;

    @Override
    @Transactional(readOnly = true)
    public List<TimeOffPeriod> timeOffFor(long staffId, LocalDate from, LocalDate to) {
        return timeOffService.getByStaffAndDateRange(staffId, from, to).stream()
                .map(TimeOffApiImpl::toPeriod)
                .toList();
    }

    private static TimeOffPeriod toPeriod(TimeOffResponseDto d) {
        return new TimeOffPeriod(d.staffId(), d.startDate(), d.endDate(), d.startTime(), d.endTime(), d.isFullDay());
    }
}

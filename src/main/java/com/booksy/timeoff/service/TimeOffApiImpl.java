package com.booksy.timeoff.service;

import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;
import com.booksy.timeoff.dto.TimeOffResponseDto;
import com.booksy.timeoff.model.TimeOff;
import com.booksy.timeoff.repository.TimeOffRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * In-process implementation of {@link TimeOffApi}.
 *
 * As well as the literal {@code [startDate, endDate]} rows, this expands recurring
 * time-off (#49) — {@code isRecurring} / {@code recurrencePattern} /
 * {@code recurrenceEndDate} were persisted but never turned into concrete
 * occurrences, so a weekly day off stopped blocking anything after its first week.
 */
@Service
@RequiredArgsConstructor
public class TimeOffApiImpl implements TimeOffApi {

    private static final int MAX_OCCURRENCES = 520; // ~10 years weekly — a safety cap

    private final TimeOffService timeOffService;
    private final TimeOffRepository repository;

    @Override
    @Transactional(readOnly = true)
    public List<TimeOffPeriod> timeOffFor(long staffId, LocalDate from, LocalDate to) {
        java.util.LinkedHashSet<TimeOffPeriod> out = new java.util.LinkedHashSet<>();
        // Literal [startDate, endDate] rows (this also returns a recurring row's first
        // occurrence; expandRecurring re-emits it, so a Set dedupes).
        timeOffService.getByStaffAndDateRange(staffId, from, to).forEach(d -> out.add(toPeriod(d)));

        for (TimeOff t : repository.findByStaffIdAndIsRecurringTrue(staffId)) {
            expandRecurring(t, from, to, out);
        }
        return new ArrayList<>(out);
    }

    /** Add every occurrence of a recurring block that overlaps [from, to]. */
    private void expandRecurring(TimeOff t, LocalDate from, LocalDate to, java.util.Set<TimeOffPeriod> out) {
        if (t.getStartDate() == null || t.getEndDate() == null) return;
        LocalDate hardEnd = t.getRecurrenceEndDate() != null && t.getRecurrenceEndDate().isBefore(to)
                ? t.getRecurrenceEndDate() : to;
        long spanDays = ChronoUnit.DAYS.between(t.getStartDate(), t.getEndDate());
        String pattern = t.getRecurrencePattern() == null ? "WEEKLY" : t.getRecurrencePattern().toUpperCase();

        for (int i = 0; i < MAX_OCCURRENCES; i++) {
            LocalDate occStart = switch (pattern) {
                case "MONTHLY" -> t.getStartDate().plusMonths(i);
                case "DAILY" -> t.getStartDate().plusDays(i);
                case "BIWEEKLY" -> t.getStartDate().plusWeeks(2L * i);
                default -> t.getStartDate().plusWeeks(i);   // WEEKLY
            };
            if (occStart.isAfter(hardEnd)) break;
            LocalDate occEnd = occStart.plusDays(spanDays);
            if (!occEnd.isBefore(from) && !occStart.isAfter(to)) {
                out.add(new TimeOffPeriod(t.getStaffId(), occStart, occEnd,
                        t.getStartTime(), t.getEndTime(), t.isFullDay()));
            }
        }
    }

    private static TimeOffPeriod toPeriod(TimeOffResponseDto d) {
        return new TimeOffPeriod(d.staffId(), d.startDate(), d.endDate(), d.startTime(), d.endTime(), d.isFullDay());
    }
}

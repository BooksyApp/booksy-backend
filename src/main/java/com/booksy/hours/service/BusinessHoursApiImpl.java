package com.booksy.hours.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.hours.dto.BusinessHoursRangeDto;
import com.booksy.hours.model.BusinessHoursException;
import com.booksy.hours.repository.BusinessHoursExceptionRepository;

/**
 * In-process implementation of {@link BusinessHoursApi}, adapting
 * {@link BusinessHoursService#getForDate}'s string-typed range DTO to typed values.
 */
@Service
@RequiredArgsConstructor
public class BusinessHoursApiImpl implements BusinessHoursApi {

    private final BusinessHoursService businessHoursService;
    private final BusinessHoursExceptionRepository exceptionRepository;   // #257

    @Override
    @Transactional(readOnly = true)
    public BusinessDayHours hoursForDate(long businessId, LocalDate date) {
        // #257: a date-range exception (holiday closure, or a single custom-hours day)
        // overrides the normal weekly-recurring hours for the date(s) it covers — this
        // is the ONE place BusinessHoursApi is implemented, so every caller (booking
        // validation, availability calculation) picks it up automatically.
        var exception = exceptionRepository
                .findFirstByBusinessIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(businessId, date, date);
        if (exception.isPresent()) {
            BusinessHoursException ex = exception.get();
            if (ex.isClosed()) {
                return new BusinessDayHours(businessId, null, null, Set.of());   // closed regardless of the weekday
            }
            return new BusinessDayHours(businessId, ex.getOpenTime(), ex.getCloseTime(), Set.of(date.getDayOfWeek()));
        }

        BusinessHoursRangeDto r = businessHoursService.getForDate(businessId, date);
        return new BusinessDayHours(businessId, parseTime(r.startTime()), parseTime(r.endTime()), parseDays(r.openDays()));
    }

    private static LocalTime parseTime(String s) {
        return s == null || s.isBlank() ? null : LocalTime.parse(s.length() == 5 ? s + ":00" : s);
    }

    private static Set<DayOfWeek> parseDays(Set<String> names) {
        if (names == null) return Set.of();
        return names.stream()
                .map(n -> DayOfWeek.valueOf(n.toUpperCase()))
                .collect(Collectors.toUnmodifiableSet());
    }
}

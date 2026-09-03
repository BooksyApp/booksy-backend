package com.booksy.hours.service;

import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.hours.dto.BusinessHoursRangeDto;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * In-process implementation of {@link BusinessHoursApi}, adapting
 * {@link BusinessHoursService#getForDate}'s string-typed range DTO to typed values.
 */
@Service
@RequiredArgsConstructor
public class BusinessHoursApiImpl implements BusinessHoursApi {

    private final BusinessHoursService businessHoursService;

    @Override
    @Transactional(readOnly = true)
    public BusinessDayHours hoursForDate(long businessId, LocalDate date) {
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

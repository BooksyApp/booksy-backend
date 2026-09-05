package com.booksy.hours.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.dto.BusinessHoursRangeDto;
import com.booksy.hours.model.BusinessHoursException;
import com.booksy.hours.repository.BusinessHoursExceptionRepository;

/** #257: date-range exceptions override the normal weekly-recurring hours. */
class BusinessHoursApiImplTest {

    private final BusinessHoursService businessHoursService = mock(BusinessHoursService.class);
    private final BusinessHoursExceptionRepository exceptions = mock(BusinessHoursExceptionRepository.class);
    private final BusinessHoursApiImpl svc = new BusinessHoursApiImpl(businessHoursService, exceptions);

    @Test
    void noExceptionFallsBackToTheNormalWeeklySchedule() {
        LocalDate date = LocalDate.of(2026, 9, 21);   // a Monday
        when(exceptions.findFirstByBusinessIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(1L, date, date))
                .thenReturn(Optional.empty());
        when(businessHoursService.getForDate(1L, date))
                .thenReturn(new BusinessHoursRangeDto(1, "10:00", "19:00", Set.of("MONDAY")));

        BusinessDayHours hours = svc.hoursForDate(1L, date);

        assertThat(hours.start()).isEqualTo(LocalTime.of(10, 0));
        assertThat(hours.isOpenOn(date)).isTrue();
    }

    @Test
    void closedExceptionOverridesAnOtherwiseOpenDay() {
        LocalDate holiday = LocalDate.of(2026, 12, 25);   // a Friday the business normally opens
        BusinessHoursException ex = new BusinessHoursException();
        ex.setBusinessId(1L);
        ex.setStartDate(holiday);
        ex.setEndDate(holiday);
        ex.setClosed(true);
        when(exceptions.findFirstByBusinessIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(1L, holiday, holiday))
                .thenReturn(Optional.of(ex));

        BusinessDayHours hours = svc.hoursForDate(1L, holiday);

        assertThat(hours.isOpenOn(holiday)).isFalse();
        // The normal weekly schedule must never be consulted once an exception applies.
        org.mockito.Mockito.verifyNoInteractions(businessHoursService);
    }

    @Test
    void customHoursExceptionOverridesTheNormalWindowButStaysOpen() {
        LocalDate eve = LocalDate.of(2026, 12, 24);
        BusinessHoursException ex = new BusinessHoursException();
        ex.setBusinessId(1L);
        ex.setStartDate(eve);
        ex.setEndDate(eve);
        ex.setClosed(false);
        ex.setOpenTime(LocalTime.of(9, 0));
        ex.setCloseTime(LocalTime.of(13, 0));
        when(exceptions.findFirstByBusinessIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(1L, eve, eve))
                .thenReturn(Optional.of(ex));

        BusinessDayHours hours = svc.hoursForDate(1L, eve);

        assertThat(hours.isOpenOn(eve)).isTrue();
        assertThat(hours.start()).isEqualTo(LocalTime.of(9, 0));
        assertThat(hours.end()).isEqualTo(LocalTime.of(13, 0));
    }

    @Test
    void exceptionCoversARangeOfDates() {
        LocalDate start = LocalDate.of(2026, 7, 1);
        LocalDate end = LocalDate.of(2026, 7, 5);
        LocalDate middleDay = LocalDate.of(2026, 7, 3);
        BusinessHoursException ex = new BusinessHoursException();
        ex.setBusinessId(1L);
        ex.setStartDate(start);
        ex.setEndDate(end);
        ex.setClosed(true);
        when(exceptions.findFirstByBusinessIdAndStartDateLessThanEqualAndEndDateGreaterThanEqual(1L, middleDay, middleDay))
                .thenReturn(Optional.of(ex));

        BusinessDayHours hours = svc.hoursForDate(1L, middleDay);

        assertThat(hours.isOpenOn(middleDay)).isFalse();
    }
}

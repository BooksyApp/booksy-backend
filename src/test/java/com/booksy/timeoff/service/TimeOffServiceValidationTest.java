package com.booksy.timeoff.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.timeoff.dto.CreateTimeOffRequest;
import com.booksy.timeoff.model.TimeOff;
import com.booksy.timeoff.repository.TimeOffRepository;

/** #191: time-off create/update validate the window and re-check conflicts. */
class TimeOffServiceValidationTest {

    private TimeOffRepository repo;
    private TimeOffService svc;

    @BeforeEach
    void setUp() {
        repo = mock(TimeOffRepository.class);
        svc = new TimeOffService(repo);
        lenient().when(repo.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    private CreateTimeOffRequest req(LocalDate startDate, LocalDate endDate,
                                     LocalTime startTime, LocalTime endTime, boolean fullDay) {
        return new CreateTimeOffRequest(1L, 7L, startDate, endDate, startTime, endTime,
                fullDay, "vacation", false, null, null, null);
    }

    @Test
    void createRejectsEndDateBeforeStartDate() {
        assertThatThrownBy(() -> svc.create(
                req(LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 5), null, null, true)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void createRejectsStartTimeNotBeforeEndTime() {
        assertThatThrownBy(() -> svc.create(
                req(LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 10),
                        LocalTime.of(14, 0), LocalTime.of(12, 0), false)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void createAcceptsAValidWindow() {
        assertThatCode(() -> svc.create(
                req(LocalDate.of(2026, 10, 10), LocalDate.of(2026, 10, 12),
                        LocalTime.of(9, 0), LocalTime.of(17, 0), false)))
                .doesNotThrowAnyException();
    }

    @Test
    void updateWithoutFlagsKeepsIsFullDayAndIsRecurring() {
        TimeOff existing = new TimeOff();
        existing.setStaffId(7L);
        existing.setStartDate(LocalDate.of(2026, 10, 10));
        existing.setEndDate(LocalDate.of(2026, 10, 12));
        existing.setFullDay(true);
        existing.setRecurring(true);
        when(repo.findById(3L)).thenReturn(Optional.of(existing));

        // #255: a partial edit that only changes the reason must not flip the flags to false
        var body = new CreateTimeOffRequest(1L, 7L, null, null, null, null, null, "updated reason", null, null, null, null);
        svc.update(3L, body);

        org.assertj.core.api.Assertions.assertThat(existing.isFullDay()).isTrue();
        org.assertj.core.api.Assertions.assertThat(existing.isRecurring()).isTrue();
        org.assertj.core.api.Assertions.assertThat(existing.getReason()).isEqualTo("updated reason");
    }

    @Test
    void updateRevalidatesTheResultingWindow() {
        TimeOff existing = new TimeOff();
        existing.setStaffId(7L);
        existing.setStartDate(LocalDate.of(2026, 10, 10));
        existing.setEndDate(LocalDate.of(2026, 10, 12));
        existing.setFullDay(true);
        when(repo.findById(3L)).thenReturn(Optional.of(existing));

        // move endDate before startDate
        assertThatThrownBy(() -> svc.update(3L,
                req(null, LocalDate.of(2026, 10, 1), null, null, true)))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }
}

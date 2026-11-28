package com.booksy.staff.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.staff.repository.StaffRepository;
import com.booksy.staff.repository.StaffWorkingHoursRepository;

/** #165: a malformed schedule entry is a 400, not a silent drop with a 201. */
class StaffWorkingHoursValidationTest {

    private StaffWorkingHoursRepository hoursRepo;
    private StaffService svc;

    @BeforeEach
    void setUp() {
        hoursRepo = mock(StaffWorkingHoursRepository.class);
        svc = new StaffService(mock(StaffRepository.class), hoursRepo,
                mock(com.booksy.booking.api.StaffAppointmentsApi.class), mock(StaffInviteService.class));
        lenient().when(hoursRepo.saveAll(any())).thenAnswer(i -> new java.util.ArrayList<>((java.util.Collection<?>) i.getArgument(0)));
    }

    private static Map<String, String[]> schedule(String day, String... times) {
        Map<String, String[]> m = new LinkedHashMap<>();
        m.put(day, times);
        return m;
    }

    @Test
    void validScheduleSaves() {
        assertThatCode(() -> svc.saveWorkingHours(1L, schedule("MONDAY", "09:00", "17:00")))
                .doesNotThrowAnyException();
        verify(hoursRepo).saveAll(any());
    }

    /** m-24: the seconds form "HH:mm:ss" is accepted by the schedule parser and stored without seconds. */
    @Test
    void secondsFormIsAcceptedAndStored() {
        var saved = svc.saveWorkingHours(1L, schedule("SATURDAY", "10:00:00", "23:30:00"));
        org.assertj.core.api.Assertions.assertThat(saved).hasSize(1);
        org.assertj.core.api.Assertions.assertThat(saved.get(0).getEndTime()).isEqualTo(java.time.LocalTime.of(23, 30));
        org.assertj.core.api.Assertions.assertThat(saved.get(0).getStartTime()).isEqualTo(java.time.LocalTime.of(10, 0));
    }

    @Test
    void unparseableTimeIsRejectedAndNothingSaved() {
        assertThatThrownBy(() -> svc.saveWorkingHours(1L, schedule("MONDAY", "9am", "5pm")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400")
                .hasMessageContaining("MONDAY");
        verify(hoursRepo, never()).saveAll(any());
    }

    @Test
    void startNotBeforeEndIsRejected() {
        assertThatThrownBy(() -> svc.saveWorkingHours(1L, schedule("TUESDAY", "18:00", "09:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        verify(hoursRepo, never()).saveAll(any());
    }

    @Test
    void missingEndTimeIsRejected() {
        assertThatThrownBy(() -> svc.saveWorkingHours(1L, schedule("WEDNESDAY", "09:00")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
    }

    @Test
    void oneBadEntryRejectsTheWholeRequest() {
        Map<String, String[]> mixed = new LinkedHashMap<>();
        mixed.put("MONDAY", new String[]{"09:00", "17:00"});
        mixed.put("TUESDAY", new String[]{"bad", "17:00"});

        assertThatThrownBy(() -> svc.saveWorkingHours(1L, mixed))
                .isInstanceOf(ResponseStatusException.class);
        verify(hoursRepo, never()).saveAll(any());
    }
}

package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.booksy.booking.service.StaffAssignmentService.Mode;
import com.booksy.booking.service.StaffAssignmentService.Row;

/** The three "any master" rules, as pure ordering. */
class StaffAssignmentServiceTest {

    private static final LocalDateTime T = LocalDateTime.of(2026, 11, 16, 10, 0);

    @Test
    void fairGoesToTheLowestEarnerThisWeek() {
        List<Long> order = StaffAssignmentService.order(Mode.FAIR_EARNINGS, List.of(
                new Row(1, 300, 0, null, null), new Row(2, 120.5, 4, T, null), new Row(3, 200, 0, null, null)));
        assertThat(order).containsExactly(2L, 3L, 1L);
    }

    @Test
    void fairTiesGoToFewerBookingsThatDayThenLongestSinceAssigned() {
        List<Long> order = StaffAssignmentService.order(Mode.FAIR_EARNINGS, List.of(
                new Row(1, 100, 3, null, null), new Row(2, 100, 1, T, null),
                new Row(3, 100, 1, T.minusDays(2), null), new Row(4, 100, 1, null, null)));
        assertThat(order).containsExactly(4L, 3L, 2L, 1L);
    }

    @Test
    void roundRobinGoesToWhoWasAssignedLongestAgoNeverFirst() {
        List<Long> order = StaffAssignmentService.order(Mode.ROUND_ROBIN, List.of(
                new Row(1, 0, 0, T, null), new Row(2, 999, 0, T.minusHours(5), null), new Row(3, 0, 0, null, null)));
        assertThat(order).containsExactly(3L, 2L, 1L);
    }

    @Test
    void priorityFollowsTheSalonsOrderUnorderedLast() {
        List<Long> order = StaffAssignmentService.order(Mode.PRIORITY, List.of(
                new Row(1, 0, 0, null, null), new Row(2, 0, 0, null, 2), new Row(3, 0, 0, null, 1)));
        assertThat(order).containsExactly(3L, 2L, 1L);
    }

    @Test
    void unknownModeFallsBackToFair() {
        assertThat(Mode.parse("nonsense")).isEqualTo(Mode.FAIR_EARNINGS);
        assertThat(Mode.parse(null)).isEqualTo(Mode.FAIR_EARNINGS);
    }
}

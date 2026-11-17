package com.booksy.business.controller;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;

import org.junit.jupiter.api.Test;

class TimeOfDayTest {

    @Test
    void windows() {
        assertThat(TimeOfDay.window("morning")).containsExactly(LocalTime.of(6, 0), LocalTime.of(12, 0));
        assertThat(TimeOfDay.window(" Afternoon ")).containsExactly(LocalTime.of(12, 0), LocalTime.of(17, 0));
        assertThat(TimeOfDay.window("EVENING")).containsExactly(LocalTime.of(17, 0), LocalTime.of(23, 0));
        assertThat(TimeOfDay.window("night")).isNull();
    }
}

package com.booksy.staff.dto;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record StaffDto(
        Long id,
        Long businessId,
        String role,
        String name,
        String email,
        String phone,
        String position,
        String avatarUrl,
        Map<DayOfWeek, LocalTime> workingHoursStart,
        Map<DayOfWeek, LocalTime> workingHoursEnd
) {
}

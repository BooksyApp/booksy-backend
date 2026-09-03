package com.booksy.timeoff.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.LocalDate;
import java.time.LocalTime;

public record TimeOffResponseDto(
    Long staffId,   // #158: was int — truncated staff ids above 2^31
    LocalDate startDate,
    LocalDate endDate,
    LocalTime startTime,
    LocalTime endTime,
    @JsonProperty("isFullDay") boolean isFullDay
) {}

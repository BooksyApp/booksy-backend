package com.booksy.booking.service;

import com.booksy.booking.dto.TimeOffResponse;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.time.LocalDate;

@Service
@RequiredArgsConstructor
@Slf4j
public class TimeOffClient {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(TimeOffClient.class);

    private final com.booksy.timeoff.service.TimeOffService timeOffService;

    @CircuitBreaker(name = "timeOffService", fallbackMethod = "getStaffTimeOffFallback")
    public Flux<TimeOffResponse> getStaffTimeOff(int staffId, LocalDate startDate, LocalDate endDate) {
        logger.debug("Fetching time-off for staffId: {} from in-process TimeOffService, range {} - {}", staffId, startDate, endDate);

        java.util.List<com.booksy.timeoff.dto.TimeOffResponseDto> list = timeOffService.getByStaffAndDateRange((long) staffId, startDate, endDate);
        return Flux.fromIterable(list).map(dto -> {
            TimeOffResponse r = new TimeOffResponse();
            r.setStaffId(dto.staffId());
            r.setStartDate(dto.startDate());
            r.setEndDate(dto.endDate());
            r.setStartTime(dto.startTime());
            r.setEndTime(dto.endTime());
            r.setFullDay(dto.isFullDay());
            return r;
        });
    }

    public Flux<TimeOffResponse> getStaffTimeOffFallback(int staffId, LocalDate startDate, LocalDate endDate, Throwable t) {
        log.warn("Circuit breaker fallback triggered for time-off service. Returning empty flux for staffId: {}", staffId);
        // Return empty flux - assume no time-off if service is down
        return Flux.empty();
    }
}
package com.booksy.booking.service;

import com.booksy.booking.dto.BusinessHoursResponse;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.LocalDate;

@Service
@RequiredArgsConstructor
@Slf4j
public class BusinessHoursClient {

    private final com.booksy.hours.service.BusinessHoursService businessHoursService;

    @CircuitBreaker(name = "businessHoursService", fallbackMethod = "getBusinessHoursFallback")
    public Mono<BusinessHoursResponse> getBusinessHours(int businessId, LocalDate date) {
        log.debug("Fetching business hours for businessId: {} via in-process BusinessHoursService, date: {}", businessId, date);

        com.booksy.hours.dto.BusinessHoursRangeDto dto = businessHoursService.getForDate((long) businessId, date);

        BusinessHoursResponse resp = new BusinessHoursResponse();
        resp.setBusinessId(dto.businessId());
        try {
            resp.setStartTime(java.time.LocalTime.parse(dto.startTime()));
            resp.setEndTime(java.time.LocalTime.parse(dto.endTime()));
        } catch (Exception e) {
            // fallback to defaults if parsing fails
            resp.setStartTime(java.time.LocalTime.of(9,0));
            resp.setEndTime(java.time.LocalTime.of(17,0));
        }
        java.util.Set<java.time.DayOfWeek> days = new java.util.HashSet<>();
        if (dto.openDays() != null) {
            for (String s : dto.openDays()) {
                try {
                    days.add(java.time.DayOfWeek.valueOf(s));
                } catch (Exception ignored) {}
            }
        }
        resp.setOpenDays(days);
        return Mono.just(resp);
    }

    public Mono<BusinessHoursResponse> getBusinessHoursFallback(int businessId, LocalDate date, Throwable t) {
        log.warn("Circuit breaker fallback triggered for business hours service. Using default hours for businessId: {} date: {}", businessId, date);
        // Return default business hours (9 AM - 5 PM, Monday-Friday)
        return Mono.just(BusinessHoursResponse.createDefault(businessId, date));
    }
}
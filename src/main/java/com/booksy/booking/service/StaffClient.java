package com.booksy.booking.service;

import com.booksy.booking.dto.StaffResponse;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class StaffClient {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(StaffClient.class);

    private final com.booksy.staff.service.StaffService staffService;

    @CircuitBreaker(name = "staffService", fallbackMethod = "getStaffDetailsFallback")
    public Mono<StaffResponse> getStaffDetails(int staffId) {
        logger.debug("Fetching staff details for staffId: {} via in-process StaffService", staffId);

        com.booksy.staff.dto.StaffDto dto = staffService.getById((long) staffId);
        StaffResponse r = new StaffResponse();
        r.setId(dto.id() != null ? dto.id().intValue() : staffId);
        r.setName(dto.name());
        r.setWorkingHoursStart(dto.workingHoursStart());
        r.setWorkingHoursEnd(dto.workingHoursEnd());
        return Mono.just(r);
    }

    @CircuitBreaker(name = "staffService", fallbackMethod = "getAllStaffFallback")
    public Flux<StaffResponse> getAllStaff() {
        logger.debug("Fetching all staff via in-process StaffService");

        java.util.List<com.booksy.staff.dto.StaffDto> all = staffService.getAllActive(null);
        return Flux.fromIterable(all)
                .map(dto -> {
                    StaffResponse r = new StaffResponse();
                    r.setId(dto.id() != null ? dto.id().intValue() : 0);
                    r.setName(dto.name());
                    r.setWorkingHoursStart(dto.workingHoursStart());
                    r.setWorkingHoursEnd(dto.workingHoursEnd());
                    return r;
                });
    }

    public Flux<StaffResponse> getAllStaffFallback(Throwable t) {
        logger.warn("Circuit breaker fallback triggered for getAllStaff. Returning empty flux.");
        return Flux.empty();
    }

    public Mono<StaffResponse> getStaffDetailsFallback(int staffId, Throwable t) {
        logger.warn("Circuit breaker fallback triggered for staff service. Creating basic staff response for staffId: {}", staffId);
        // Return basic staff info with default working hours if service is down
        StaffResponse fallback = new StaffResponse();
        fallback.setId(staffId);
        fallback.setName("Staff #" + staffId);
        return Mono.just(fallback);
    }
}
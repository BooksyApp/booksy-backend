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

import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class ServiceCatalogClient {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(ServiceCatalogClient.class);

    private final com.booksy.catalog.service.ServiceCatalogService serviceCatalogService;

    @CircuitBreaker(name = "serviceCatalogService", fallbackMethod = "getServiceStaffFallback")
    public Flux<StaffResponse> getServiceStaff(int serviceId) {
        logger.debug("Fetching staff for serviceId: {} from in-process ServiceCatalogService", serviceId);

        java.util.List<com.booksy.catalog.dto.StaffRefDto> refs = serviceCatalogService.getStaffForService((long) serviceId);

        return Flux.fromIterable(refs)
                .map(ref -> {
                    StaffResponse r = new StaffResponse();
                    r.setId(ref.id());
                    r.setName(ref.name());
                    r.setWorkingHoursStart(ref.workingHoursStart());
                    r.setWorkingHoursEnd(ref.workingHoursEnd());
                    return r;
                });
    }

    public Flux<StaffResponse> getServiceStaffFallback(int serviceId, Throwable t) {
        logger.warn("Circuit breaker fallback triggered for service catalog. Returning empty flux for serviceId: {}", serviceId);
        return Flux.empty();
    }

    @CircuitBreaker(name = "serviceCatalogService", fallbackMethod = "getServiceInfoFallback")
    public Mono<ServiceInfo> getServiceInfo(int serviceId) {
        logger.debug("Fetching service info for serviceId: {} via in-process ServiceCatalogService", serviceId);

        com.booksy.catalog.dto.ServiceDto dto = serviceCatalogService.getServiceById((long) serviceId);
        ServiceInfo info = new ServiceInfo();
        info.setId(dto.id() != null ? dto.id().intValue() : serviceId);
        info.setName(dto.name());
        info.setDurationMinutes(dto.durationMinutes() != null ? dto.durationMinutes() : 60);
        info.setBookingInterval(dto.bookingInterval() != null ? dto.bookingInterval() : 0);
        info.setPaddingBefore(dto.paddingBefore() != null ? dto.paddingBefore() : 0);
        info.setPaddingAfter(dto.paddingAfter() != null ? dto.paddingAfter() : 0);
        info.setProcessingDuring(dto.processingDuring() != null ? dto.processingDuring() : 0);
        info.setProcessingAfter(dto.processingAfter() != null ? dto.processingAfter() : 0);

        return Mono.just(info);
    }

    public Mono<ServiceInfo> getServiceInfoFallback(int serviceId, Throwable t) {
        logger.warn("Circuit breaker fallback for service info. Returning default for serviceId: {}", serviceId);
        ServiceInfo fallback = new ServiceInfo();
        fallback.setId(serviceId);
        fallback.setName("Service #" + serviceId);
        fallback.setDurationMinutes(60);
        return Mono.just(fallback);
    }

    // Simple DTO for service information
    public static class ServiceInfo {
        private int id;
        private String name;
        private int durationMinutes;
        private int bookingInterval; // minutes between offered start times; 0 = step by duration
        private int paddingBefore;   // buffer minutes reserved before the appointment
        private int paddingAfter;    // buffer minutes reserved after the appointment
        private int processingDuring; // client-visit minutes after active work where staff is FREE
        private int processingAfter;  // additional client-visit minutes where staff is FREE

        // getters and setters
        public int getId() { return id; }
        public void setId(int id) { this.id = id; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public int getDurationMinutes() { return durationMinutes; }
        public void setDurationMinutes(int durationMinutes) { this.durationMinutes = durationMinutes; }
        public int getBookingInterval() { return bookingInterval; }
        public void setBookingInterval(int bookingInterval) { this.bookingInterval = bookingInterval; }
        public int getPaddingBefore() { return paddingBefore; }
        public void setPaddingBefore(int paddingBefore) { this.paddingBefore = paddingBefore; }
        public int getPaddingAfter() { return paddingAfter; }
        public void setPaddingAfter(int paddingAfter) { this.paddingAfter = paddingAfter; }
        public int getProcessingDuring() { return processingDuring; }
        public void setProcessingDuring(int processingDuring) { this.processingDuring = processingDuring; }
        public int getProcessingAfter() { return processingAfter; }
        public void setProcessingAfter(int processingAfter) { this.processingAfter = processingAfter; }
    }
}
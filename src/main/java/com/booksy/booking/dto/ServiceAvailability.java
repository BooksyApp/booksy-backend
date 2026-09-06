package com.booksy.booking.dto;

import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ServiceAvailability {
    private int serviceId;
    private String serviceName;
    private int durationMinutes;
    private List<AvailableMaster> availableMasters;
    private List<AvailableDate> availableDates;
    /**
     * #491: why the calendar is empty, when it is empty for a reason the caller can act on.
     * Null means "nothing special" — genuinely booked out. Currently only
     * BUSINESS_HOURS_NOT_CONFIGURED.
     */
    private String unavailableReason;

    public static ServiceAvailability empty() {
        return new ServiceAvailability();
    }

    // Add setters for Lombok
    public void setServiceId(int serviceId) {
        this.serviceId = serviceId;
    }

    public void setServiceName(String serviceName) {
        this.serviceName = serviceName;
    }

    public void setDurationMinutes(int durationMinutes) {
        this.durationMinutes = durationMinutes;
    }

    public void setAvailableMasters(List<AvailableMaster> availableMasters) {
        this.availableMasters = availableMasters;
    }

    public void setAvailableDates(List<AvailableDate> availableDates) {
        this.availableDates = availableDates;
    }

    public String getUnavailableReason() {
        return unavailableReason;
    }

    public void setUnavailableReason(String unavailableReason) {
        this.unavailableReason = unavailableReason;
    }

    public List<AvailableDate> getAvailableDates() {
        return availableDates;
    }
}

package com.booksy.booking.dto;

import java.math.BigDecimal;
import java.util.List;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Real bookable start times for a service on a single date.
 * Times are the salon's local wall-clock time in "HH:mm" (24h) — the same
 * representation appointments are stored in (Appointment.startTime is a LocalTime).
 * The customer app displays and re-sends these strings unchanged.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DailySlots {
    private int serviceId;
    private String date;            // yyyy-MM-dd
    private int durationMinutes;
    private List<String> availableSlots; // e.g. ["09:00","09:15",...]
    /**
     * FG-W1-12: for a group class, the free seats per slot ("N yer qalıb"); null for a normal
     * service (omitted from JSON).
     */
    private java.util.Map<String, Integer> seatsLeft;
    /** FG-W4-06: the service's highest peak percent (e.g. 15), null when it has no peak rules. */
    private BigDecimal peakPercent;
    /** FG-W4-06: each slot's final price (HH:mm to price), only when the service has peak rules. */
    private java.util.Map<String, BigDecimal> slotPrices;
    /** The salon's start-time step in minutes (Ayarlar > Onlayn rezerv > Vaxt addımı); null on old paths. */
    private Integer slotIntervalMinutes;
    /** When this day has no free time: the next date (yyyy-MM-dd) that has, within two weeks; else null. */
    private String nextAvailableDate;

    public DailySlots(int serviceId, String date, int durationMinutes, List<String> availableSlots,
            java.util.Map<String, Integer> seatsLeft, BigDecimal peakPercent,
            java.util.Map<String, BigDecimal> slotPrices) {
        this(serviceId, date, durationMinutes, availableSlots, seatsLeft, peakPercent, slotPrices, null, null);
    }

    public DailySlots(int serviceId, String date, int durationMinutes, List<String> availableSlots) {
        this(serviceId, date, durationMinutes, availableSlots, null);
    }

    public DailySlots(int serviceId, String date, int durationMinutes, List<String> availableSlots,
            java.util.Map<String, Integer> seatsLeft) {
        this(serviceId, date, durationMinutes, availableSlots, seatsLeft, null, null);
    }

    public static DailySlots empty(int serviceId, String date, int durationMinutes) {
        return new DailySlots(serviceId, date, durationMinutes, List.of());
    }
}

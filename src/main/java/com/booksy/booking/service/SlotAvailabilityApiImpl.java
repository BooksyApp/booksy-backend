package com.booksy.booking.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.booksy.booking.api.SlotAvailabilityApi;

@Service
@RequiredArgsConstructor
@Slf4j
public class SlotAvailabilityApiImpl implements SlotAvailabilityApi {

    /** Probing every service of a big menu for every salon would be a scan, so cap it. */
    static final int MAX_SERVICES_PROBED = 6;
    static final int MAX_SERVICES_PER_STAFF = 4;

    private final AvailabilityCalculationService availability;
    // Search filter and "next free" hints are read paths: cached by availability version.
    private final AvailabilityCache cache;
    // Review R-8: "today" is the salon's day, not the UTC server's (Baku is UTC+4).
    private final SalonClock salonClock;

    @Override
    public long availabilityVersion(long businessId) {
        return cache.version(businessId);
    }

    @Override
    public boolean hasFreeSlot(long businessId, List<Long> serviceIds, LocalDate date, LocalTime from,
                               LocalTime to) {
        if (serviceIds == null || date == null) return false;
        int probed = 0;
        for (Long sid : serviceIds) {
            if (sid == null || probed++ >= MAX_SERVICES_PROBED) continue;
            try {
                List<String> slots = cache
                        .dailySlots((int) businessId, sid.intValue(), date, null).getAvailableSlots();
                for (String hhmm : slots) {
                    LocalTime t = LocalTime.parse(hhmm);
                    if ((from == null || !t.isBefore(from)) && (to == null || t.isBefore(to))) return true;
                }
            } catch (Exception e) {
                log.debug("Slot probe failed business={} service={}: {}", businessId, sid, e.toString());
            }
        }
        return false;
    }

    @Override
    public List<LocalDateTime> nextSlots(long businessId, List<Long> serviceIds, int count, int daysAhead) {
        if (serviceIds == null || serviceIds.isEmpty() || count < 1) return List.of();
        java.util.TreeSet<LocalDateTime> found = new java.util.TreeSet<>();
        LocalDate start = salonClock.today(businessId);
        for (int d = 0; d < Math.max(1, daysAhead) && found.size() < count; d++) {
            LocalDate day = start.plusDays(d);
            int probed = 0;
            for (Long sid : serviceIds) {
                if (sid == null || probed++ >= MAX_SERVICES_PROBED) continue;
                try {
                    for (String hhmm : cache.dailySlots((int) businessId, sid.intValue(), day, null).getAvailableSlots()) {
                        found.add(LocalDateTime.of(day, LocalTime.parse(hhmm)));
                    }
                } catch (Exception e) {
                    log.debug("Next-slots probe failed business={} service={}: {}", businessId, sid, e.toString());
                }
            }
        }
        return found.stream().limit(count).toList();
    }

    @Override
    public LocalDateTime nextFree(long businessId, long staffId, List<Long> serviceIds, int daysAhead) {
        if (serviceIds == null || serviceIds.isEmpty()) return null;
        LocalDate start = salonClock.today(businessId);
        for (int d = 0; d < Math.max(1, daysAhead); d++) {
            LocalDate day = start.plusDays(d);
            LocalTime best = null;
            int probed = 0;
            for (Long sid : serviceIds) {
                if (sid == null || probed++ >= MAX_SERVICES_PER_STAFF) continue;
                try {
                    List<String> slots = cache.dailySlots(
                            (int) businessId, sid.intValue(), day, (int) staffId).getAvailableSlots();
                    if (!slots.isEmpty()) {
                        LocalTime t = LocalTime.parse(slots.get(0));
                        if (best == null || t.isBefore(best)) best = t;
                    }
                } catch (Exception e) {
                    log.debug("Next-free probe failed staff={} service={}: {}", staffId, sid, e.toString());
                }
            }
            if (best != null) return LocalDateTime.of(day, best);
        }
        return null;
    }
}

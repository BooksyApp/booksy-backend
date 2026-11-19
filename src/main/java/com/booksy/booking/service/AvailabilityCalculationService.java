package com.booksy.booking.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.booking.dto.*;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;

/**
 * Availability + slot engine.
 *
 * Was a reactive ({@code Mono}/{@code Flux}/{@code .block()}) pipeline over five
 * {@code WebClient} "clients" pointing at dead microservice hosts — every call failed
 * and the circuit breakers returned empty fallbacks, so {@code /availability} and
 * {@code /slots} silently returned nothing (#62, #63). It now calls the other modules'
 * in-process {@code api} beans directly and runs synchronously.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AvailabilityCalculationService {

    private final ServiceCatalogApi serviceCatalogApi;
    private final StaffDirectoryApi staffDirectoryApi;
    private final BusinessHoursApi businessHoursApi;
    private final TimeOffApi timeOffApi;
    private final AppointmentRepository appointmentRepository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;   // booking policy lookup

    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    /** Overridable in tests; production reads the real (UTC) instant. */
    java.time.Clock clock = java.time.Clock.systemUTC();
    private static final int[] ZERO_PAD = {0, 0};

    /**
     * Coarse per-date availability (staff ids + a slot count) for the next
     * {@code daysAhead} days, considering business hours, staff working hours,
     * staff time-off and existing appointments.
     */
    @Transactional(readOnly = true)
    public ServiceAvailability calculateServiceAvailability(int studioId, int serviceId, int daysAhead) {
        LocalDate startDate = LocalDate.now(zoneOf(studioId)); // LR-09: the salon's today
        LocalDate endDate = startDate.plusDays(Math.max(0, daysAhead - 1)); // #146: inclusive loop -> exactly daysAhead days
        log.debug("Availability studioId={} serviceId={} {}..{}", studioId, serviceId, startDate, endDate);

        List<AvailableMaster> staffList = resolveServiceStaff(studioId, serviceId);
        ServiceInfo info = resolveServiceInfo(serviceId);

        ServiceAvailability result = new ServiceAvailability();
        result.setServiceId(serviceId);
        result.setServiceName(info.name());
        result.setDurationMinutes(info.durationMinutes());
        result.setAvailableMasters(staffList);

        if (staffList.isEmpty()) {
            result.setAvailableDates(List.of());
            return result;
        }

        List<AvailableDate> dates = new ArrayList<>();
        for (LocalDate date = startDate; !date.isAfter(endDate); date = date.plusDays(1)) {
            dates.add(calculateDateAvailability(studioId, serviceId, staffList, date, info.durationMinutes()));
        }
        result.setAvailableDates(dates);

        // #491: toMaster set isAvailable=true unconditionally, so one response could report
        // a master as available while every single date listed availableMasterIds as empty.
        // A master is available exactly when some date in the window can take them.
        Set<Integer> bookableStaffIds = dates.stream()
                .filter(d -> d.getAvailableMasterIds() != null)
                .flatMap(d -> d.getAvailableMasterIds().stream())
                .collect(Collectors.toSet());
        staffList.forEach(m -> m.setIsAvailable(bookableStaffIds.contains(m.getId())));

        // #491: a business whose business_hours rows exist but have every day disabled
        // produced an empty calendar for every date with no signal at all — the customer
        // reads it as "fully booked" and the owner never learns the salon is unbookable.
        // Only businesses with NO rows fall back to the default window, so this state is
        // reachable and silent. Say so instead.
        if (bookableStaffIds.isEmpty() && businessHours(studioId, startDate).getOpenDays().isEmpty()) {
            result.setUnavailableReason("BUSINESS_HOURS_NOT_CONFIGURED");
        }
        return result;
    }

    /**
     * The concrete bookable start times (HH:mm) for a service on one date:
     * business hours ∩ staff working hours − time-off − existing appointments,
     * with the service duration fitting, stepped by the booking interval and
     * padding reserved before/after each candidate.
     */
    @Transactional(readOnly = true)
    /**
     * The staff who can perform this service. Public so the per-staff availability
     * endpoint can iterate the same list the slot calculation uses — asking a different
     * source would be a second definition of "who works here" waiting to diverge.
     */
    public List<AvailableMaster> staffForService(int studioId, int serviceId) {
        return resolveServiceStaff(studioId, serviceId);
    }

    /** Fallback when a business has set no notice of its own. */
    private static final int DEFAULT_MIN_LEAD_MINUTES = 30;

    private java.time.ZoneId zoneOf(int studioId) {
        try {
            List<String> rows = jdbcTemplate.queryForList(
                    "SELECT timezone FROM businesses WHERE id = ?", String.class, studioId);
            if (!rows.isEmpty() && rows.get(0) != null && !rows.get(0).isBlank()) {
                return java.time.ZoneId.of(rows.get(0));
            }
        } catch (Exception e) {
            log.warn("Timezone lookup failed for business {}: {}", studioId, e.toString());
        }
        return SalonClock.MARKET_DEFAULT; // LR-09: never the UTC server zone
    }

    private Integer maxDaysAhead(int studioId) {
        try {
            List<Integer> rows = jdbcTemplate.queryForList(
                    "SELECT max_booking_days_ahead FROM businesses WHERE id = ?", Integer.class, studioId);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            return null;
        }
    }

    private int minNoticeMinutes(int studioId) {
        try {
            List<Integer> rows = jdbcTemplate.queryForList(
                    "SELECT min_booking_notice_minutes FROM businesses WHERE id = ?", Integer.class, studioId);
            return rows.isEmpty() || rows.get(0) == null ? DEFAULT_MIN_LEAD_MINUTES : rows.get(0);
        } catch (Exception e) {
            return DEFAULT_MIN_LEAD_MINUTES;
        }
    }

    public DailySlots calculateDailySlots(int studioId, int serviceId, LocalDate date, Integer staffId) {
        return calculateDailySlots(studioId, serviceId, date, staffId, 0);
    }

    /**
     * Same as above for a visit of several services booked back to back: {@code serviceId}
     * is the first one and {@code extraMinutes} the combined length of the rest, so a start
     * time is only offered when the whole chain fits (web booking flow, UX-24). The step
     * between start times still comes from the first service.
     */
    public DailySlots calculateDailySlots(
            int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes) {
        return calculateDailySlots(studioId, serviceId, date, staffId, extraMinutes, null);
    }

    /**
     * As above, seen by {@code holderKey}: other people's live slot holds (UX-2) count as
     * busy, this holder's own does not. A null key sees every live hold as busy.
     */
    public DailySlots calculateDailySlots(
            int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes, String holderKey) {
        return calculateDailySlots(studioId, serviceId, date, staffId, extraMinutes, holderKey, false);
    }

    /**
     * As above. {@code skipNotice} (FG-W4-03, VIP clients) drops the salon's minimum notice and
     * nothing else: opening hours, the booking window and existing bookings still apply.
     */
    public DailySlots calculateDailySlots(
            int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes, String holderKey,
            boolean skipNotice) {
        return calculateDailySlots(studioId, serviceId, date, staffId, extraMinutes, holderKey, skipNotice, null);
    }

    /**
     * As above with the step between start times set by the caller. FG-W3-01: a package asks "is
     * this staff member free for a step that starts at 10:45", which the step service's own
     * interval would never offer; the package planner passes a fine grid and reads the answer.
     */
    public DailySlots calculateDailySlots(
            int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes, String holderKey,
            boolean skipNotice, Integer intervalOverride) {
        int extra = Math.max(0, extraMinutes);
        if (date.isBefore(LocalDate.now(zoneOf(studioId)))) {
            return DailySlots.empty(serviceId, date.toString(), 60);
        }

        List<AvailableMaster> allStaff = resolveServiceStaff(studioId, serviceId);
        List<AvailableMaster> staffList = staffId == null
                ? allStaff
                : allStaff.stream().filter(s -> s.getId() == staffId.intValue()).collect(Collectors.toList());
        if (staffList.isEmpty()) {
            return DailySlots.empty(serviceId, date.toString(), 60);
        }

        BusinessHoursResponse businessHours = businessHours(studioId, date);
        List<TimeOffResponse> timeOffs = staffTimeOff(staffList, date);
        List<Appointment> appointments = new ArrayList<>(bookedAppointments(studioId, date));
        appointments.addAll(heldAsAppointments(studioId, date, holderKey));
        ServiceInfo info = resolveServiceInfo(serviceId);

        int duration = info.durationMinutes() > 0 ? info.durationMinutes() : 60;
        if (!businessHours.isOpenOn(date)) {
            return DailySlots.empty(serviceId, date.toString(), duration);
        }
        int interval = intervalOverride != null && intervalOverride > 0 ? intervalOverride
                : info.bookingInterval() > 0 ? info.bookingInterval() : duration;
        int padBefore = Math.max(0, info.paddingBefore());
        int padAfter = Math.max(0, info.paddingAfter());
        int visitTotal = duration + Math.max(0, info.processingDuring()) + Math.max(0, info.processingAfter())
                + extra;
        duration += extra;

        // Each existing appointment reserves buffer per ITS OWN service's padding.
        Map<Long, int[]> padByService = new HashMap<>();
        padByService.put((long) serviceId, new int[]{padBefore, padAfter});
        for (Appointment a : appointments) {
            if (a.getStatus() != null && !"CANCELLED".equalsIgnoreCase(a.getStatus())) {
                padByService.computeIfAbsent(a.getServiceId(), sid ->
                        serviceCatalogApi.findService(sid)
                                .map(si -> new int[]{Math.max(0, si.paddingBefore()), Math.max(0, si.paddingAfter())})
                                .orElse(ZERO_PAD));
            }
        }

        TreeSet<LocalTime> slots = new TreeSet<>();
        java.time.LocalDateTime salonNow = SalonClock.now(zoneOf(studioId), clock); // LR-09
        // FG-W2-02: each staff member is evaluated with their own duration when they set one.
        Map<Integer, Integer> staffDurations = staffDurations(serviceId);
        for (AvailableMaster staff : staffList) {
            Integer own = staffDurations.get(staff.getId());
            int staffDuration = own != null ? own + extra : duration;
            int staffVisitTotal = own != null ? visitTotal - (duration - extra) + own : visitTotal;
            addStaffSlots(slots, staff, date, businessHours, timeOffs, appointments,
                    staffDuration, staffVisitTotal, interval, padBefore, padAfter, padByService, info.parallelClients(),
                    salonNow);
        }
        // FG-W1-12: a group class takes several clients in the same session. Its sessions block
        // the instructor like any booking, so the generic pass above closed them after the first
        // participant; re-open each session's exact start while seats remain, close it when full.
        java.util.Map<String, Integer> seatsLeft = null;
        int[] cls = classCapacity(serviceId);
        if (cls != null) {
            int cap = cls[0];
            java.util.Set<Integer> staffIds = staffList.stream().map(AvailableMaster::getId).collect(Collectors.toSet());
            Map<String, Integer> perSession = new HashMap<>();
            for (Appointment a : appointments) {
                if (a.getServiceId() != serviceId || a.getStartTime() == null || !staffIds.contains((int) a.getStaffId())
                        || (a.getStatus() != null && "CANCELLED".equalsIgnoreCase(a.getStatus()))) {
                    continue;
                }
                perSession.merge(a.getStaffId() + "@" + a.getStartTime(), 1, Integer::sum);
            }
            Map<LocalTime, Integer> emptiest = new HashMap<>();  // start → least-enrolled session
            for (Map.Entry<String, Integer> e : perSession.entrySet()) {
                LocalTime start = LocalTime.parse(e.getKey().substring(e.getKey().indexOf('@') + 1));
                emptiest.merge(start, e.getValue(), Math::min);
            }
            seatsLeft = new java.util.LinkedHashMap<>();
            for (Map.Entry<LocalTime, Integer> e : emptiest.entrySet()) {
                if (e.getValue() < cap) slots.add(e.getKey());
                else slots.remove(e.getKey());
            }
            for (LocalTime t : slots) {
                Integer least = emptiest.get(t);
                seatsLeft.put(HHMM.format(t), least == null ? cap : Math.max(0, cap - least));
            }
        }
        // A time that has already passed today is not a slot. Only whole past dates were
        // filtered, so at midday the app still offered 10:00 and 11:00 — bookable, and
        // impossible. The lead time keeps a customer from booking a slot starting in two
        // minutes, which no salon can staff.
        // Compared in the salon's own zone. Slot strings are naive local times — 14:00
        // means two in the afternoon at the salon — and the server runs UTC, so filtering
        // against the server clock left past slots on offer for as long as the offset.
        java.time.ZoneId zone = zoneOf(studioId);
        // The salon's own minimum notice (Setup > Booking policy). Thirty minutes is
        // wrong for both a barber who can take a walk-in and a spa that needs a day.
        // Applied as a point in time, not only to today: a 24-hour notice at 10:00 closes
        // tomorrow before 10:00 too. It used to be checked for today alone, so those
        // times were offered and then refused at the last step.
        java.time.LocalDateTime earliest =
                java.time.LocalDateTime.now(zone).plusMinutes(skipNotice ? 0 : minNoticeMinutes(studioId));
        if (date.isBefore(earliest.toLocalDate())) {
            slots.clear();
        } else if (date.equals(earliest.toLocalDate())) {
            slots.headSet(earliest.toLocalTime()).clear();
        }
        // And the far end of the window, which the booking endpoint enforces but the
        // slots did not — a date past it showed a full day of times that all failed.
        Integer maxDays = maxDaysAhead(studioId);
        if (maxDays != null && date.isAfter(java.time.LocalDate.now(zone).plusDays(maxDays))) {
            slots.clear();
        }

        List<String> formatted = slots.stream().map(HHMM::format).collect(Collectors.toList());
        log.debug("Slots service={} {} staff={}: {}", serviceId, date, staffId, formatted.size());
        if (seatsLeft != null) seatsLeft.keySet().retainAll(new java.util.HashSet<>(formatted));
        return new DailySlots(serviceId, date.toString(), duration, formatted, seatsLeft);
    }

    private void addStaffSlots(TreeSet<LocalTime> out, AvailableMaster staff, LocalDate date,
            BusinessHoursResponse businessHours, List<TimeOffResponse> timeOffs,
            List<Appointment> appointments, int duration, int visitTotal, int interval, int padBefore, int padAfter,
            Map<Long, int[]> padByService, int parallelClients, java.time.LocalDateTime salonNow) {

        StaffResponse sd = getStaffDetailsSync(staff.getId());
        if (sd == null) return;
        DayOfWeek dow = date.getDayOfWeek();
        if (!sd.isWorkingOn(dow)) return;
        for (TimeOffResponse t : timeOffs) {
            if (t.conflictsWith(staff.getId(), date)) return; // full-day block
        }
        LocalTime staffStart = sd.getWorkingStartTime(dow);
        LocalTime staffEnd = sd.getWorkingEndTime(dow);
        if (staffStart == null || staffEnd == null) return;

        LocalTime effStart = businessHours.getStartTime().isAfter(staffStart) ? businessHours.getStartTime() : staffStart;
        LocalTime effEnd = businessHours.getEndTime().isBefore(staffEnd) ? businessHours.getEndTime() : staffEnd;
        if (!effStart.isBefore(effEnd)) return;

        List<Appointment> busy = appointments.stream()
            .filter(a -> a.getStaffId() == staff.getId()
                    && date.equals(a.getAppointmentDate())
                    && a.getStatus() != null && !"CANCELLED".equalsIgnoreCase(a.getStatus())
                    && a.getStartTime() != null && a.getEndTime() != null)
            .collect(Collectors.toList());

        int step = interval > 0 ? interval : (duration > 0 ? duration : 60);

        for (LocalTime t = effStart; !t.plusMinutes(visitTotal).isAfter(effEnd); t = t.plusMinutes(step)) {
            if (slotAlreadyStarted(date, t, salonNow)) continue;
            // Partial-day time-off narrows the day rather than blocking it.
            LocalTime slotEndActive = t.plusMinutes(duration);
            boolean offBlocked = false;
            for (TimeOffResponse to : timeOffs) {
                if (to.conflictsWithSlot(staff.getId(), date, t, slotEndActive)) { offBlocked = true; break; }
            }
            if (offBlocked) continue;

            LocalTime candStart = minusClamped(t, padBefore);
            LocalTime candEnd = plusClamped(slotEndActive, padAfter);
            boolean conflict = false;
            int overlapping = 0;
            boolean overlapsStrict = false;
            for (Appointment a : busy) {
                int[] ep = padByService.getOrDefault(a.getServiceId(), ZERO_PAD);
                LocalTime existStart = minusClamped(a.getStartTime(), ep[0]);
                LocalTime existEnd = plusClamped(a.getEndTime(), ep[1]);
                if (candStart.isBefore(existEnd) && existStart.isBefore(candEnd)) {
                    overlapping++;
                    if (!a.isAllowsParallel()) overlapsStrict = true;
                }
            }
            // Parallel clients: overlap is fine while every booking it overlaps allows it too
            // and the staff member is under this service's limit (0 = no limit).
            if (overlapping > 0) {
                conflict = parallelClients == 1 || overlapsStrict
                        || (parallelClients > 0 && overlapping >= parallelClients);
            }
            if (!conflict) out.add(t);
        }
    }

    private static LocalTime minusClamped(LocalTime t, int minutes) {
        if (minutes <= 0) return t;
        long s = t.toSecondOfDay() - minutes * 60L;
        return s <= 0 ? LocalTime.MIN : LocalTime.ofSecondOfDay(s);
    }

    /**
     * LR-09: a slot that has started on the salon's clock is not offered. "Today" used to
     * be the server's (UTC) date, so between 00:00 and 04:00 in Baku the UTC date was still
     * yesterday, nothing counted as today, and the night's past slots stayed on offer.
     */
    static boolean slotAlreadyStarted(LocalDate date, LocalTime start, java.time.LocalDateTime salonNow) {
        return date.equals(salonNow.toLocalDate()) && start.isBefore(salonNow.toLocalTime());
    }

    private static LocalTime plusClamped(LocalTime t, int minutes) {
        if (minutes <= 0) return t;
        long s = t.toSecondOfDay() + minutes * 60L;
        return s >= 86400 ? LocalTime.MAX : LocalTime.ofSecondOfDay(s);
    }

    private AvailableDate calculateDateAvailability(int studioId, int serviceId,
            List<AvailableMaster> staffList, LocalDate date, int serviceDurationMinutes) {

        if (date.isBefore(LocalDate.now(zoneOf(studioId)))) {
            AvailableDate emptyDate = new AvailableDate();
            emptyDate.setDate(date.toString());
            emptyDate.setHasAvailability(false);
            emptyDate.setAvailableSlotsCount(0);
            emptyDate.setAvailableMasterIds(Collections.emptyList());
            return emptyDate;
        }

        BusinessHoursResponse businessHours = businessHours(studioId, date);
        List<TimeOffResponse> timeOffs = staffTimeOff(staffList, date);
        List<Appointment> appointments = bookedAppointments(studioId, date);
        int duration = serviceDurationMinutes > 0 ? serviceDurationMinutes : 60;

        List<Integer> availableStaffIds = new ArrayList<>();
        Map<Integer, Integer> staffDurations = staffDurations(serviceId);   // FG-W2-02
        for (AvailableMaster staff : staffList) {
            if (isStaffAvailable(staff, date, businessHours, timeOffs, appointments,
                    staffDurations.getOrDefault(staff.getId(), duration))) {
                availableStaffIds.add(staff.getId());
            }
        }
        // #491: availableSlotsCount used to step by the service duration while
        // calculateDailySlots steps by the booking interval, so the date picker showed 18
        // for a day whose slot list then returned 35. Derive the count from the same
        // generator the /slots endpoint uses — they cannot disagree now.
        int totalSlots = availableStaffIds.isEmpty()
                ? 0
                : calculateDailySlots(studioId, serviceId, date, null).getAvailableSlots().size();

        AvailableDate result = new AvailableDate();
        result.setDate(date.toString());
        result.setHasAvailability(!availableStaffIds.isEmpty() && totalSlots > 0);
        result.setAvailableSlotsCount(totalSlots);
        result.setAvailableMasterIds(availableStaffIds);
        return result;
    }

    private boolean isStaffAvailable(AvailableMaster staff, LocalDate date,
            BusinessHoursResponse businessHours, List<TimeOffResponse> timeOffs,
            List<Appointment> appointments, int serviceDurationMinutes) {

        if (!businessHours.isOpenOn(date)) return false;

        StaffResponse staffDetails = getStaffDetailsSync(staff.getId());
        if (staffDetails == null) return false;
        if (!staffDetails.isWorkingOn(date.getDayOfWeek())) return false;

        for (TimeOffResponse timeOff : timeOffs) {
            if (timeOff.conflictsWith(staff.getId(), date)) return false;
        }
        return true;
    }

    private int calculateAvailableSlotsForStaff(AvailableMaster staff, LocalDate date,
            BusinessHoursResponse businessHours, List<Appointment> appointments, int serviceDurationMinutes) {

        StaffResponse staffDetails = getStaffDetailsSync(staff.getId());
        if (staffDetails == null) return 0;

        LocalTime businessStart = businessHours.getStartTime();
        LocalTime businessEnd = businessHours.getEndTime();
        LocalTime staffStart = staffDetails.getWorkingStartTime(date.getDayOfWeek());
        LocalTime staffEnd = staffDetails.getWorkingEndTime(date.getDayOfWeek());
        if (staffStart == null || staffEnd == null) return 0;

        LocalTime effectiveStart = businessStart.isAfter(staffStart) ? businessStart : staffStart;
        LocalTime effectiveEnd = businessEnd.isBefore(staffEnd) ? businessEnd : staffEnd;
        if (!effectiveStart.isBefore(effectiveEnd)) return 0;

        long totalMinutes = ChronoUnit.MINUTES.between(effectiveStart, effectiveEnd);
        int totalSlots = (int) (totalMinutes / serviceDurationMinutes);

        long bookedSlots = appointments.stream()
            .filter(apt -> apt.getStaffId() == staff.getId()
                    && date.equals(apt.getAppointmentDate())
                    && apt.getStatus() != null && !"CANCELLED".equalsIgnoreCase(apt.getStatus()))
            .count();

        return Math.max(0, totalSlots - (int) bookedSlots);
    }

    // ── data access via in-process module apis ──────────────────────────────

    private List<AvailableMaster> resolveServiceStaff(int studioId, int serviceId) {
        // Another salon's service is nobody's here. /studios/1/services/2 used to answer with
        // salon 1's whole team and their free times for salon 2's service.
        java.util.Optional<ServiceInfo> service = serviceCatalogApi.findService(serviceId);
        if (service.isPresent() && service.get().businessId() != null
                && service.get().businessId().longValue() != studioId) {
            return List.of();
        }
        List<Long> ids = serviceCatalogApi.assignedStaffIds(serviceId);
        List<AvailableMaster> masters = new ArrayList<>();
        for (Long id : ids) {
            staffDirectoryApi.findStaff(id).ifPresent(s -> masters.add(toMaster(s.id(), s.name())));
        }
        if (masters.isEmpty()) {
            // Fall back to every active staff member at the studio.
            for (StaffInfo s : staffDirectoryApi.activeStaff(studioId)) {
                masters.add(toMaster(s.id(), s.name()));
            }
        }
        return masters;
    }

    private static AvailableMaster toMaster(long id, String rawName) {
        AvailableMaster m = new AvailableMaster();
        m.setId((int) id);
        String name = rawName != null ? rawName : "Staff " + id;
        m.setName(name);
        m.setAvatarUrl(null);
        m.setInitials(name.substring(0, Math.min(2, name.length())).toUpperCase());
        m.setIsAvailable(true);
        return m;
    }

    /** FG-W2-02: staff id → their own duration for this service (only staff who set one). */
    private Map<Integer, Integer> staffDurations(int serviceId) {
        Map<Integer, Integer> out = new HashMap<>();
        for (com.booksy.catalog.api.StaffServiceOverride o : serviceCatalogApi.staffOverrides(serviceId)) {
            if (o.durationMinutes() != null && o.durationMinutes() > 0) out.put((int) o.staffId(), o.durationMinutes());
        }
        return out;
    }

    private ServiceInfo resolveServiceInfo(int serviceId) {
        return serviceCatalogApi.findService(serviceId)
                .orElseGet(() -> new ServiceInfo(serviceId, null, "Service #" + serviceId, 60, 0, 0, 0, 0, 0));
    }

    private BusinessHoursResponse businessHours(int businessId, LocalDate date) {
        BusinessDayHours h = businessHoursApi.hoursForDate(businessId, date);
        Set<DayOfWeek> openDays = h.openDays() != null ? h.openDays() : Set.of();
        LocalTime start = h.start() != null ? h.start() : LocalTime.of(9, 0);
        LocalTime end = h.end() != null ? h.end() : LocalTime.of(17, 0);
        return new BusinessHoursResponse(businessId, start, end, openDays);
    }

    private List<TimeOffResponse> staffTimeOff(List<AvailableMaster> staffList, LocalDate date) {
        List<TimeOffResponse> out = new ArrayList<>();
        for (AvailableMaster m : staffList) {
            for (TimeOffPeriod p : timeOffApi.timeOffFor(m.getId(), date, date)) {
                out.add(new TimeOffResponse((int) p.staffId(), p.startDate(), p.endDate(),
                        p.start(), p.end(), p.fullDay()));
            }
        }
        return out;
    }

    /** FG-W1-12: {capacity} when the service is a group class, else null. */
    private int[] classCapacity(int serviceId) {
        if (jdbcTemplate == null) return null;
        try {
            List<Map<String, Object>> r = jdbcTemplate.queryForList(
                    "SELECT is_class, max_participants FROM services WHERE id = ?", serviceId);
            if (r.isEmpty() || !Boolean.TRUE.equals(r.get(0).get("is_class"))) return null;
            Object m = r.get(0).get("max_participants");
            int cap = m instanceof Number n && n.intValue() > 0 ? n.intValue() : 1;
            return new int[] {cap};
        } catch (Exception e) {
            return null;
        }
    }

    /** Other holders' live slot holds, shaped like appointments so they block the same way. */
    private List<Appointment> heldAsAppointments(int businessId, LocalDate date, String holderKey) {
        List<Appointment> out = new ArrayList<>();
        try {
            java.time.Instant now = clock.instant(); // testable; was Instant.now()
            List<SlotHoldService.HoldRow> rows = SlotHoldService.holdsOn(jdbcTemplate, businessId, date);
            if (rows == null) return out;
            for (SlotHoldService.HoldRow h : rows) {
                if (!h.liveAt(now) || h.staffId() == null) continue;
                if (holderKey != null && holderKey.equals(h.holderKey())) continue;
                out.add(new Appointment(0L, businessId, h.staffId(), null, h.firstServiceId(), date,
                        h.start(), h.end(), "CONFIRMED"));
            }
        } catch (Exception e) {
            log.debug("Could not load slot holds for business {} on {}: {}", businessId, date, e.getMessage());
        }
        return out;
    }

    /**
     * Appointments this thread's search must treat as not there: a visit being moved is planned as if its own
     * rows were already gone. Always set and cleared by the one caller (try/finally); empty otherwise.
     */
    public static final ThreadLocal<java.util.Set<Long>> IGNORED_APPOINTMENTS =
            ThreadLocal.withInitial(java.util.Set::of);

    private List<Appointment> bookedAppointments(int businessId, LocalDate date) {
        try {
            List<Appointment> all = appointmentRepository.findByBusinessIdAndAppointmentDate(businessId, date);
            java.util.Set<Long> ignored = IGNORED_APPOINTMENTS.get();
            if (ignored.isEmpty() || all == null) return all;
            List<Appointment> kept = new ArrayList<>();
            for (Appointment a : all) if (a.getId() == null || !ignored.contains(a.getId())) kept.add(a);
            return kept;
        } catch (Exception e) {
            log.debug("Could not load appointments for business {} on {}: {}", businessId, date, e.getMessage());
            return new ArrayList<>();
        }
    }

    /** Cached per staff id for the duration of a request cycle. */
    @Cacheable(value = "staffDetails", key = "#staffId", unless = "#result == null")  // #148
    public StaffResponse getStaffDetailsSync(int staffId) {
        return staffDirectoryApi.findStaff(staffId)
                .map(s -> {
                    StaffResponse r = new StaffResponse();
                    r.setId((int) s.id());
                    r.setName(s.name());
                    r.setWorkingHoursStart(s.workStart());
                    r.setWorkingHoursEnd(s.workEnd());
                    return r;
                })
                .orElse(null);
    }
}

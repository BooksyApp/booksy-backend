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

import com.booksy.booking.availability.SlotEngine;
import com.booksy.booking.dto.*;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.catalog.api.ServiceInfo;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.staff.api.TimeSpan;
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
    private static final int DEFAULT_MIN_LEAD_MINUTES = 0;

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
     * this staff member free for a step that starts at 10:45", which the salon's grid would never
     * offer; the package planner passes a fine grid and reads the answer.
     *
     * <p>The arithmetic is {@link SlotEngine}'s (docs/availability-algorithm.md): integer minutes,
     * half-open intervals, each booking blocking its own padding and cleanup buffer, start times on
     * the salon's grid ({@code businesses.slot_interval_minutes}, anchored at the day's opening time).
     */
    public DailySlots calculateDailySlots(
            int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes, String holderKey,
            boolean skipNotice, Integer intervalOverride) {
        DayPlan plan = plan(studioId, serviceId, date, staffId, extraMinutes, holderKey, skipNotice, intervalOverride);
        if (plan.dayReason() != null) {
            DailySlots empty = DailySlots.empty(serviceId, date.toString(), plan.duration());
            empty.setSlotIntervalMinutes(plan.salonStep());
            return empty;
        }

        TreeSet<LocalTime> slots = new TreeSet<>();
        for (SlotEngine.StaffDay d : plan.days()) {
            for (int m : SlotEngine.starts(d, plan.needs().get(d.staffId()), plan.grid(), plan.earliest())) {
                slots.add(LocalTime.of(m / 60, m % 60));
            }
        }
        // FG-W1-12: a group class takes several clients in the same session. Its sessions block
        // the instructor like any booking, so the generic pass above closed them after the first
        // participant; re-open each session's exact start while seats remain, close it when full.
        java.util.Map<String, Integer> seatsLeft = null;
        int[] cls = classCapacity(serviceId);
        if (cls != null) {
            int cap = cls[0];
            java.util.Set<Long> staffIds = plan.days().stream().map(SlotEngine.StaffDay::staffId)
                    .collect(Collectors.toSet());
            Map<String, Integer> perSession = new HashMap<>();
            for (Appointment a : plan.appointments()) {
                if (a.getServiceId() != serviceId || a.getStartTime() == null || !staffIds.contains(a.getStaffId())
                        || releasesTime(a.getStatus())) {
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
        // Lead time / "already started" also for class sessions re-opened above.
        slots.removeIf(t -> SlotEngine.startMinute(t) < plan.earliest());

        List<String> formatted = slots.stream().map(HHMM::format).collect(Collectors.toList());
        log.debug("Slots service={} {} staff={}: {}", serviceId, date, staffId, formatted.size());
        if (seatsLeft != null) seatsLeft.keySet().retainAll(new java.util.HashSet<>(formatted));
        DailySlots out = new DailySlots(serviceId, date.toString(), plan.duration(), formatted, seatsLeft);
        out.setSlotIntervalMinutes(plan.salonStep());
        return out;
    }

    /**
     * Why {@code start} is not bookable ({@link SlotEngine.Reason#OK} when it is). Exactly as strict as
     * {@link #calculateDailySlots}: OK if and only if the same call lists {@code start}. Over several staff
     * the reason closest to bookable is reported (e.g. SLOT_TAKEN before OUTSIDE_HOURS).
     */
    public SlotEngine.Reason explain(int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes,
                                     String holderKey, boolean skipNotice, LocalTime start) {
        DailySlots offered = calculateDailySlots(studioId, serviceId, date, staffId, extraMinutes, holderKey, skipNotice);
        if (offered.getAvailableSlots() != null && offered.getAvailableSlots().contains(HHMM.format(start))) {
            return SlotEngine.Reason.OK;
        }
        DayPlan plan = plan(studioId, serviceId, date, staffId, extraMinutes, holderKey, skipNotice, null);
        if (plan.dayReason() != null) return plan.dayReason();
        int m = SlotEngine.startMinute(start);
        SlotEngine.Reason best = null;
        for (SlotEngine.StaffDay d : plan.days()) {
            SlotEngine.Reason r = SlotEngine.check(d, plan.needs().get(d.staffId()), m, plan.earliest(), plan.grid());
            if (r != SlotEngine.Reason.OK && (best == null || r.specificity() < best.specificity())) best = r;
        }
        return best == null ? SlotEngine.Reason.SLOT_TAKEN : best;
    }

    /** The salon's start-time grid on {@code date}: its step and the opening minute it is counted from. */
    public SlotEngine.Grid grid(int studioId, LocalDate date) {
        BusinessHoursResponse bh = businessHours(studioId, date);
        return new SlotEngine.Grid(policy(studioId).step(), SlotEngine.startMinute(bh.getStartTime()));
    }

    /**
     * The start-time grid for one service: the service's own booking interval when it has one
     * ({@code services.booking_interval} > 0, salon-hub "Booking interval"), else the salon's step; always
     * counted from the day's opening time.
     */
    public SlotEngine.Grid grid(int studioId, LocalDate date, long serviceId) {
        SlotEngine.Grid salon = grid(studioId, date);
        int own = serviceStep(resolveServiceInfo((int) serviceId), salon.step());
        return own == salon.step() ? salon : new SlotEngine.Grid(own, salon.anchor());
    }

    /** A service's step between start times: its booking interval when set (1-720 minutes), else {@code salonStep}. */
    static int serviceStep(ServiceInfo info, int salonStep) {
        int bi = info == null ? 0 : info.bookingInterval();
        return bi > 0 && bi <= SlotEngine.DAY_MINUTES / 2 ? bi : salonStep;
    }

    /**
     * Minutes the given add-ons add to a visit at this salon: the same rows the booking sums (active, this
     * business), so the slot list and the create path agree. Unknown ids add nothing.
     */
    public int addonMinutes(int businessId, List<Long> addonIds) {
        if (addonIds == null || addonIds.isEmpty() || jdbcTemplate == null) return 0;
        int total = 0;
        for (Long id : addonIds) {   // summed per id like the booking (a repeated id counts twice there too)
            if (id == null) continue;
            try {
                List<Integer> d = jdbcTemplate.queryForList(
                        "SELECT COALESCE(duration, 0) FROM addons WHERE id = ? AND business_id = ? AND is_active = true",
                        Integer.class, id, businessId);
                if (!d.isEmpty() && d.get(0) != null) total += Math.max(0, d.get(0));
            } catch (Exception e) {
                log.debug("Add-on {} lookup failed: {}", id, e.toString());
            }
        }
        return total;
    }

    /** Cleanup buffer after a service, minutes (services.padding_after). */
    public int bufferAfter(long serviceId) {
        return Math.max(0, resolveServiceInfo((int) serviceId).paddingAfter());
    }

    /**
     * The service's category (services.category_id), or null when it has none or the lookup fails. Two
     * services of one category (two hair services) are on the same part of the client, so a basket never
     * runs them at the same time even when the salon allows parallel work.
     */
    public Long serviceCategory(long serviceId) {
        if (jdbcTemplate == null) return null;
        try {
            List<Long> r = jdbcTemplate.queryForList("SELECT category_id FROM services WHERE id = ?", Long.class, serviceId);
            return r == null || r.isEmpty() ? null : r.get(0);
        } catch (Exception e) {
            log.debug("Category lookup failed for service {}: {}", serviceId, e.toString());
            return null;
        }
    }

    /** Before-padding of a service, minutes (services.padding_before). */
    public int padBefore(long serviceId) {
        return Math.max(0, resolveServiceInfo((int) serviceId).paddingBefore());
    }

    /**
     * Everything the engine needs for one service on one date. {@code dayReason} is set (and the rest
     * empty) when the whole day is out: past, beyond the booking horizon, closed, or nobody can do it.
     */
    record DayPlan(int duration, int salonStep, SlotEngine.Reason dayReason, List<SlotEngine.StaffDay> days,
                   Map<Long, SlotEngine.Need> needs, SlotEngine.Grid grid, int earliest, List<Appointment> appointments) {
        static DayPlan out(int duration, int step, SlotEngine.Reason why) {
            return new DayPlan(duration, step, why, List.of(), Map.of(), null, SlotEngine.DAY_MINUTES, List.of());
        }
    }

    /** The salon's online-booking policy, read once per calculation. */
    record Policy(java.time.ZoneId zone, int step, int leadMinutes, Integer maxDaysAhead) {}

    /**
     * Lead time and horizon live in two pairs of columns (V50 {@code min_lead_time_minutes}/{@code max_advance_days}
     * from Settings, V81 {@code min_booking_notice_minutes}/{@code max_booking_days_ahead} from the profile). The
     * slot list used one pair and the write-time validator the other, so they could disagree. The engine now
     * applies the stricter of each: the larger notice and the shorter horizon.
     */
    Policy policy(int studioId) {
        java.time.ZoneId zone = SalonClock.MARKET_DEFAULT;
        int step = SlotEngine.DEFAULT_STEP;
        int lead = DEFAULT_MIN_LEAD_MINUTES;
        Integer maxDays = null;
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT timezone, slot_interval_minutes, min_booking_notice_minutes, min_lead_time_minutes, "
                            + "max_booking_days_ahead, max_advance_days FROM businesses WHERE id = ?", studioId);
            if (rows != null && !rows.isEmpty()) {
                Map<String, Object> r = rows.get(0);
                if (r.get("timezone") instanceof String tz && !tz.isBlank()) {
                    try {
                        zone = java.time.ZoneId.of(tz.trim());
                    } catch (Exception ignored) {
                        // unknown zone id: the market default
                    }
                }
                step = SlotEngine.normaliseStep(r.get("slot_interval_minutes") instanceof Number n ? n.intValue() : null);
                int notice = r.get("min_booking_notice_minutes") instanceof Number n ? n.intValue() : DEFAULT_MIN_LEAD_MINUTES;
                int leadSetting = r.get("min_lead_time_minutes") instanceof Number n ? n.intValue() : 0;
                lead = Math.max(0, Math.max(notice, leadSetting));
                for (String col : new String[] {"max_booking_days_ahead", "max_advance_days"}) {
                    if (r.get(col) instanceof Number n && n.intValue() > 0) {
                        maxDays = maxDays == null ? n.intValue() : Math.min(maxDays, n.intValue());
                    }
                }
            }
        } catch (Exception e) {
            log.warn("Booking policy lookup failed for business {}: {}", studioId, e.toString());
        }
        return new Policy(zone, step, lead, maxDays);
    }

    /** First allowed start minute of {@code date} given the earliest allowed moment (seconds round up). */
    static int earliestMinute(LocalDate date, java.time.LocalDateTime earliest) {
        if (date.isBefore(earliest.toLocalDate())) return SlotEngine.DAY_MINUTES;
        if (date.isAfter(earliest.toLocalDate())) return Integer.MIN_VALUE;
        return (earliest.toLocalTime().toSecondOfDay() + 59) / 60;
    }

    DayPlan plan(int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes, String holderKey,
                 boolean skipNotice, Integer intervalOverride) {
        int extra = Math.max(0, extraMinutes);
        Policy policy = policy(studioId);
        java.time.LocalDateTime salonNow = SalonClock.now(policy.zone(), clock); // LR-09: the salon's clock
        if (date.isBefore(salonNow.toLocalDate())) {
            return DayPlan.out(60, policy.step(), SlotEngine.Reason.BELOW_LEAD_TIME);
        }
        // The far end of the window, which the booking endpoint enforces but the slots did not.
        if (policy.maxDaysAhead() != null && date.isAfter(salonNow.toLocalDate().plusDays(policy.maxDaysAhead()))) {
            return DayPlan.out(60, policy.step(), SlotEngine.Reason.BEYOND_MAX_ADVANCE);
        }

        List<AvailableMaster> allStaff = resolveServiceStaff(studioId, serviceId);
        List<AvailableMaster> staffList = staffId == null
                ? allStaff
                : allStaff.stream().filter(s -> s.getId() == staffId.intValue()).collect(Collectors.toList());
        if (staffList.isEmpty()) {
            return DayPlan.out(60, policy.step(), SlotEngine.Reason.STAFF_NOT_WORKING);
        }

        BusinessHoursResponse businessHours = businessHours(studioId, date);
        ServiceInfo info = resolveServiceInfo(serviceId);
        int base = info.durationMinutes() > 0 ? info.durationMinutes() : 60;
        if (!businessHours.isOpenOn(date)) {
            return DayPlan.out(base, policy.step(), SlotEngine.Reason.CLOSED_DAY);
        }
        List<Appointment> appointments = new ArrayList<>(bookedAppointments(studioId, date));
        appointments.addAll(heldAsAppointments(studioId, date, holderKey));

        // The service's own booking interval (salon-hub "Booking interval") wins over the salon's step.
        int serviceStep = serviceStep(info, policy.step());
        int step = intervalOverride != null && intervalOverride > 0 ? intervalOverride : serviceStep;
        SlotEngine.Grid grid = new SlotEngine.Grid(step, SlotEngine.startMinute(businessHours.getStartTime()));
        // The salon's minimum notice, as a point in time: a 24-hour notice at 10:00 closes tomorrow
        // before 10:00 too. Zero notice still drops starts that have already begun (LR-09).
        int lead = skipNotice ? 0 : policy.leadMinutes();
        int earliest = earliestMinute(date, salonNow.plusMinutes(lead));

        int processing = Math.max(0, info.processingDuring()) + Math.max(0, info.processingAfter());
        Map<Long, int[]> padByService = new HashMap<>();
        padByService.put((long) serviceId, new int[] {Math.max(0, info.paddingBefore()), Math.max(0, info.paddingAfter())});
        Map<Integer, Integer> staffDurations = staffDurations(serviceId); // FG-W2-02
        Map<Integer, List<TimeOffPeriod>> offs = new HashMap<>();
        for (AvailableMaster m : staffList) offs.put(m.getId(), timeOffApi.timeOffFor(m.getId(), date, date));

        List<SlotEngine.StaffDay> days = new ArrayList<>();
        Map<Long, SlotEngine.Need> needs = new HashMap<>();
        for (AvailableMaster staff : staffList) {
            Integer own = staffDurations.get(staff.getId());
            int serviceMinutes = (own != null ? own : base) + extra;
            needs.put((long) staff.getId(), new SlotEngine.Need(Math.max(0, info.paddingBefore()), serviceMinutes,
                    processing, Math.max(0, info.paddingAfter()), info.parallelClients()));
            days.add(staffDay(staff.getId(), date, businessHours, offs.get(staff.getId()), appointments, padByService));
        }
        return new DayPlan(base + extra, serviceStep, null, days, needs, grid, earliest, appointments);
    }

    /**
     * Statuses whose time is free again: a cancelled (or declined) booking, a no-show and a completed
     * visit (it can only be completed now or earlier, so whatever is left of its window is free).
     * PENDING (awaiting the salon's confirmation) and CONFIRMED hold the staff member.
     * The SQL twin is {@link #HOLDS_TIME_SQL}; the no_overlap_booking constraint (V411) agrees.
     */
    public static boolean releasesTime(String status) {
        return status != null && ("CANCELLED".equalsIgnoreCase(status) || "NO_SHOW".equalsIgnoreCase(status) || "COMPLETED".equalsIgnoreCase(status));
    }

    /** SQL predicate on {@code status}: the booking still holds its time (see {@link #releasesTime}). */
    public static final String HOLDS_TIME_SQL = "status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED')";

    /** One staff member's day in engine terms: working window, blocked spans, busy spans. */
    private SlotEngine.StaffDay staffDay(int staffId, LocalDate date, BusinessHoursResponse businessHours,
            List<TimeOffPeriod> timeOffs, List<Appointment> appointments, Map<Long, int[]> padByService) {
        SlotEngine.Span work = null;
        List<SlotEngine.Span> blocked = new ArrayList<>();
        // The staff member's own windows that day: shifts written for the date replace the weekly hours
        // (same rule as the rota; several rows = a split shift), else the weekly hours for the weekday.
        List<SlotEngine.Span> windows = new ArrayList<>();
        List<TimeSpan> shifts = staffDirectoryApi.shiftsOn(staffId, date);
        if (shifts != null && !shifts.isEmpty()) {
            for (TimeSpan t : shifts) {
                if (t.start() != null && t.end() != null) {
                    windows.add(new SlotEngine.Span(SlotEngine.startMinute(t.start()),
                            Math.max(SlotEngine.startMinute(t.start()), SlotEngine.endMinute(t.end()))));
                }
            }
        } else {
            StaffResponse sd = getStaffDetailsSync(staffId);
            DayOfWeek dow = date.getDayOfWeek();
            if (sd != null && sd.isWorkingOn(dow) && sd.getWorkingStartTime(dow) != null
                    && sd.getWorkingEndTime(dow) != null) {
                int s = SlotEngine.startMinute(sd.getWorkingStartTime(dow));
                windows.add(new SlotEngine.Span(s, Math.max(s, SlotEngine.endMinute(sd.getWorkingEndTime(dow)))));
            }
        }
        // Intersected with the salon's hours. An appointment is stored as LocalTime start/end on one date,
        // so a visit ending at midnight (24:00) cannot be saved: the last client minute is 23:59.
        int open = SlotEngine.startMinute(businessHours.getStartTime());
        int close = Math.min(SlotEngine.endMinute(businessHours.getEndTime()), SlotEngine.DAY_MINUTES - 1);
        windows.sort((a, b) -> Integer.compare(a.start(), b.start()));
        int prevEnd = -1;
        for (SlotEngine.Span w : windows) {
            int ws = Math.max(open, w.start());
            int we = Math.min(close, w.end());
            if (ws >= we) continue;
            if (work == null) {
                work = new SlotEngine.Span(ws, we);
            } else {
                if (ws > prevEnd) blocked.add(new SlotEngine.Span(prevEnd, ws)); // the gap of a split shift
                work = new SlotEngine.Span(work.start(), Math.max(work.end(), we));
            }
            prevEnd = Math.max(prevEnd, we);
        }
        // Recurring blocks (lunch, deliveries): the staff member's own and the salon-wide ones.
        List<TimeSpan> recurring = staffDirectoryApi.blocksOn(staffId, date);
        for (TimeSpan b : recurring == null ? List.<TimeSpan>of() : recurring) {
            if (b.start() == null || b.end() == null) continue;
            int s = SlotEngine.startMinute(b.start());
            int e = SlotEngine.endMinute(b.end());
            if (s < e) blocked.add(new SlotEngine.Span(s, e));
        }
        for (TimeOffPeriod p : timeOffs == null ? List.<TimeOffPeriod>of() : timeOffs) {
            if (date.isBefore(p.startDate()) || date.isAfter(p.endDate())) continue;
            if (p.fullDay() || (p.start() == null && p.end() == null)) {
                blocked.add(new SlotEngine.Span(0, SlotEngine.DAY_MINUTES));
                continue;
            }
            int s = p.start() == null ? 0 : SlotEngine.startMinute(p.start());
            int e = p.end() == null ? SlotEngine.DAY_MINUTES : SlotEngine.endMinute(p.end());
            if (s < e) blocked.add(new SlotEngine.Span(s, e));
        }
        List<SlotEngine.Busy> busy = new ArrayList<>();
        for (Appointment a : appointments) {
            if (a.getStaffId() != staffId || !date.equals(a.getAppointmentDate())
                    || a.getStatus() == null || releasesTime(a.getStatus())
                    || a.getStartTime() == null || a.getEndTime() == null) {
                continue;
            }
            // Each existing booking blocks its OWN service's padding and cleanup buffer.
            int[] pad = padByService.computeIfAbsent(a.getServiceId(), sid -> serviceCatalogApi.findService(sid)
                    .map(si -> new int[] {Math.max(0, si.paddingBefore()), Math.max(0, si.paddingAfter())})
                    .orElse(ZERO_PAD));
            busy.add(new SlotEngine.Busy(SlotEngine.startMinute(a.getStartTime()) - pad[0],
                    SlotEngine.endMinute(a.getEndTime()) + pad[1], a.isAllowsParallel()));
        }
        return new SlotEngine.StaffDay(staffId, work, blocked, busy);
    }

    /**
     * LR-09: a slot that has started on the salon's clock is not offered. "Today" used to
     * be the server's (UTC) date, so between 00:00 and 04:00 in Baku the UTC date was still
     * yesterday, nothing counted as today, and the night's past slots stayed on offer.
     */
    static boolean slotAlreadyStarted(LocalDate date, LocalTime start, java.time.LocalDateTime salonNow) {
        return date.equals(salonNow.toLocalDate()) && start.isBefore(salonNow.toLocalTime());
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
                    && apt.getStatus() != null && !releasesTime(apt.getStatus()))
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
            staffDirectoryApi.findStaff(id).filter(StaffInfo::visible)
                    .ifPresent(s -> masters.add(toMaster(s.id(), s.name())));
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

package com.booksy.booking.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.BookingConflict;
import com.booksy.business.api.BusinessBookingRulesApi;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.staff.api.TimeSpan;
import com.booksy.timeoff.api.TimeOffApi;
import com.booksy.timeoff.api.TimeOffPeriod;

/**
 * Enforces the same scheduling rules the availability engine computes — at write time (#47).
 *
 * {@code createBooking}/{@code updateBooking} previously only checked past-date + staff
 * overlap, so an admin (or, before #36, the public alias) could book on a closed day,
 * outside opening hours, or straight through a staff member's time-off.
 *
 * Rule violations are 422 (the request is well-formed but not schedulable); an
 * already-taken slot stays 409 and is handled at the SQL layer.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BookingScheduleValidator {

    private final BusinessHoursApi businessHoursApi;
    private final StaffDirectoryApi staffDirectoryApi;
    private final TimeOffApi timeOffApi;
    private final ServiceCatalogApi serviceCatalogApi;
    private final BusinessBookingRulesApi bookingRulesApi;

    /** Overridable in tests; production always reads the real (UTC) instant. */
    java.time.Clock clock = java.time.Clock.systemUTC();

    /** Throws 422 for the first violated rule (kept for callers that cannot override). */
    public void validate(long businessId, long staffId, LocalDate date, LocalTime start, LocalTime end) {
        List<BookingConflict> found = collect(businessId, staffId, date, start, end);
        if (!found.isEmpty()) throw reject(found.get(0).detail());
    }

    /**
     * Every scheduling rule the request breaks, not just the first — the salon sees the full
     * list in one confirm dialog and may override it (permission permitting).
     */
    public List<BookingConflict> collect(long businessId, long staffId, LocalDate date, LocalTime start, LocalTime end) {
        List<BookingConflict> out = new ArrayList<>();
        if (date == null || start == null || end == null) return out; // caller already 400s on this

        // #292: the business's booking-window policy (lead time + how far ahead).
        BusinessBookingRulesApi.BookingRules rules = bookingRulesApi.rules(businessId);
        LocalDateTime slot = LocalDateTime.of(date, start);
        // LR-09: measured on the salon's clock — the server runs UTC, the slot is salon-local.
        java.time.ZoneId zone = bookingRulesApi.zone(businessId);
        LocalDateTime salonNow = SalonClock.now(zone != null ? zone : SalonClock.MARKET_DEFAULT, clock);
        if (rules.minLeadTimeMinutes() > 0
                && slot.isBefore(salonNow.plusMinutes(rules.minLeadTimeMinutes()))) {
            out.add(BookingConflict.of("MIN_LEAD_TIME",
                    "Bookings must be made at least " + rules.minLeadTimeMinutes() + " minutes ahead",
                    Map.of("minutes", rules.minLeadTimeMinutes())));
        }
        if (date.isAfter(salonNow.toLocalDate().plusDays(rules.maxAdvanceDays()))) {
            out.add(BookingConflict.of("MAX_ADVANCE",
                    "Bookings cannot be made more than " + rules.maxAdvanceDays() + " days ahead",
                    Map.of("days", rules.maxAdvanceDays())));
        }

        DayOfWeek dow = date.getDayOfWeek();

        BusinessDayHours hours = businessHoursApi.hoursForDate(businessId, date);
        if (hours != null) {
            if (!hours.isOpenOn(date)) {
                out.add(BookingConflict.of("CLOSED_DAY", "The business is closed on " + dow,
                        Map.of("day", dow.name(), "date", date.toString())));
            } else {
                if (hours.start() != null && start.isBefore(hours.start())) {
                    out.add(BookingConflict.of("OUTSIDE_HOURS",
                            "Requested time is before the business opens (" + hours.start() + ")",
                            Map.of("side", "BEFORE_OPEN", "time", hours.start().toString())));
                }
                if (hours.end() != null && end.isAfter(hours.end())) {
                    out.add(BookingConflict.of("OUTSIDE_HOURS",
                            "Requested time is after the business closes (" + hours.end() + ")",
                            Map.of("side", "AFTER_CLOSE", "time", hours.end().toString())));
                }
            }
        }

        StaffInfo staff = staffId > 0 ? staffDirectoryApi.findStaff(staffId).orElse(null) : null;
        String staffName = staff != null && staff.name() != null ? staff.name() : "";
        // Shifts written for this date replace the weekly hours (the rota's rule, and the slot engine's).
        List<TimeSpan> shifts = staff != null ? staffDirectoryApi.shiftsOn(staffId, date) : List.of();
        if (shifts != null && !shifts.isEmpty()) {
            boolean inside = false;
            for (TimeSpan sh : shifts) {
                boolean endOk = sh.end() != null
                        && (sh.end().equals(LocalTime.MIDNIGHT) || !end.isAfter(sh.end()));
                if (sh.start() != null && !start.isBefore(sh.start()) && endOk) {
                    inside = true;
                    break;
                }
            }
            if (!inside) {
                TimeSpan around = null;   // the last shift starting at or before the requested start
                for (TimeSpan sh : shifts) {
                    if (sh.start() != null && !start.isBefore(sh.start())) around = sh;
                }
                boolean before = around == null;
                LocalTime t = before ? shifts.get(0).start() : around.end();
                out.add(BookingConflict.of("STAFF_OUTSIDE_SHIFT",
                        before ? "Requested time is before the staff member's shift starts (" + t + ")"
                                : "Requested time is after the staff member's shift ends (" + t + ")",
                        Map.of("staff", staffName, "side", before ? "BEFORE_START" : "AFTER_END",
                                "time", String.valueOf(t))));
            }
        } else if (staff != null && staff.workStart() != null && !staff.workStart().isEmpty()) {
            if (!staff.worksOn(dow)) {
                out.add(BookingConflict.of("STAFF_NOT_WORKING",
                        "The selected staff member does not work on " + dow,
                        Map.of("staff", staffName, "day", dow.name())));
            } else {
                LocalTime ws = staff.workStart().get(dow);
                LocalTime we = staff.workEnd() != null ? staff.workEnd().get(dow) : null;
                if (ws != null && start.isBefore(ws)) {
                    out.add(BookingConflict.of("STAFF_OUTSIDE_SHIFT",
                            "Requested time is before the staff member starts work (" + ws + ")",
                            Map.of("staff", staffName, "side", "BEFORE_START", "time", ws.toString())));
                }
                if (we != null && end.isAfter(we)) {
                    out.add(BookingConflict.of("STAFF_OUTSIDE_SHIFT",
                            "Requested time is after the staff member finishes work (" + we + ")",
                            Map.of("staff", staffName, "side", "AFTER_END", "time", we.toString())));
                }
            }
        }

        if (staff != null) {
            // Recurring blocks (lunch, salon-wide blocks) take the time out of the slot list too.
            List<TimeSpan> blocks = staffDirectoryApi.blocksOn(staffId, date);
            for (TimeSpan b : blocks == null ? List.<TimeSpan>of() : blocks) {
                boolean untilMidnight = LocalTime.MIDNIGHT.equals(b.end());
                if (b.start() != null && b.end() != null && start.isBefore(untilMidnight ? LocalTime.MAX : b.end())
                        && end.isAfter(b.start())) {
                    out.add(BookingConflict.of("STAFF_TIME_OFF",
                            "The selected staff member is blocked " + b.start() + "-" + b.end(),
                            Map.of("staff", staffName, "start", b.start().toString(), "end", b.end().toString())));
                    break;
                }
            }
        }

        if (staffId > 0) {
            for (TimeOffPeriod off : timeOffApi.timeOffFor(staffId, date, date)) {
                if (off.blocksSlot(date, start, end)) {
                    out.add(BookingConflict.of("STAFF_TIME_OFF",
                            "The selected staff member has time off during the requested slot",
                            Map.of("staff", staffName)));
                    break;
                }
            }
        }
        return out;
    }

    /**
     * #248: a staff member must be able to perform the service they're being booked for.
     * Only enforced when the service has an explicit assignment list — a service with no
     * assignments is performable by anyone. Unassigned bookings (staffId &lt;= 0) skip.
     */
    public void assertStaffPerformsService(long serviceId, long staffId) {
        BookingConflict c = staffServiceConflict(serviceId, staffId);
        if (c != null) throw reject(c.detail());
    }

    /** The #248 rule as a conflict, or null when the staff member can perform the service. */
    public BookingConflict staffServiceConflict(long serviceId, long staffId) {
        if (staffId <= 0) {
            return null;
        }
        List<Long> assigned = serviceCatalogApi.assignedStaffIds(serviceId);
        if (!assigned.isEmpty() && !assigned.contains(staffId)) {
            String name = staffDirectoryApi.findStaff(staffId).map(StaffInfo::name).orElse("");
            return BookingConflict.of("STAFF_NOT_ASSIGNED",
                    "The selected staff member is not assigned to this service",
                    Map.of("staff", name == null ? "" : name));
        }
        return null;
    }

    private static ResponseStatusException reject(String why) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, why);
    }
}

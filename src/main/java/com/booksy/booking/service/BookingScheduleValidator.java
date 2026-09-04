package com.booksy.booking.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.BusinessBookingRulesApi;
import com.booksy.catalog.api.ServiceCatalogApi;
import com.booksy.hours.api.BusinessDayHours;
import com.booksy.hours.api.BusinessHoursApi;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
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

    public void validate(long businessId, long staffId, LocalDate date, LocalTime start, LocalTime end) {
        if (date == null || start == null || end == null) return; // caller already 400s on this

        // #292: the business's booking-window policy (lead time + how far ahead).
        BusinessBookingRulesApi.BookingRules rules = bookingRulesApi.rules(businessId);
        LocalDateTime slot = LocalDateTime.of(date, start);
        if (rules.minLeadTimeMinutes() > 0
                && slot.isBefore(LocalDateTime.now().plusMinutes(rules.minLeadTimeMinutes()))) {
            throw reject("Bookings must be made at least " + rules.minLeadTimeMinutes() + " minutes ahead");
        }
        if (date.isAfter(LocalDate.now().plusDays(rules.maxAdvanceDays()))) {
            throw reject("Bookings cannot be made more than " + rules.maxAdvanceDays() + " days ahead");
        }

        DayOfWeek dow = date.getDayOfWeek();

        BusinessDayHours hours = businessHoursApi.hoursForDate(businessId, date);
        if (hours != null) {
            if (!hours.isOpenOn(date)) {
                throw reject("The business is closed on " + dow);
            }
            if (hours.start() != null && start.isBefore(hours.start())) {
                throw reject("Requested time is before the business opens (" + hours.start() + ")");
            }
            if (hours.end() != null && end.isAfter(hours.end())) {
                throw reject("Requested time is after the business closes (" + hours.end() + ")");
            }
        }

        StaffInfo staff = staffDirectoryApi.findStaff(staffId).orElse(null);
        if (staff != null && staff.workStart() != null && !staff.workStart().isEmpty()) {
            if (!staff.worksOn(dow)) {
                throw reject("The selected staff member does not work on " + dow);
            }
            LocalTime ws = staff.workStart().get(dow);
            LocalTime we = staff.workEnd() != null ? staff.workEnd().get(dow) : null;
            if (ws != null && start.isBefore(ws)) {
                throw reject("Requested time is before the staff member starts work (" + ws + ")");
            }
            if (we != null && end.isAfter(we)) {
                throw reject("Requested time is after the staff member finishes work (" + we + ")");
            }
        }

        for (TimeOffPeriod off : timeOffApi.timeOffFor(staffId, date, date)) {
            if (off.blocksSlot(date, start, end)) {
                throw reject("The selected staff member has time off during the requested slot");
            }
        }
    }

    /**
     * #248: a staff member must be able to perform the service they're being booked for.
     * Only enforced when the service has an explicit assignment list — a service with no
     * assignments is performable by anyone. Unassigned bookings (staffId &lt;= 0) skip.
     */
    public void assertStaffPerformsService(long serviceId, long staffId) {
        if (staffId <= 0) {
            return;
        }
        List<Long> assigned = serviceCatalogApi.assignedStaffIds(serviceId);
        if (!assigned.isEmpty() && !assigned.contains(staffId)) {
            throw reject("The selected staff member is not assigned to this service");
        }
    }

    private static ResponseStatusException reject(String why) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, why);
    }
}

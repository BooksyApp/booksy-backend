package com.booksy.booking.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.api.ExternalBookingApi;
import com.booksy.booking.dto.BookingConflict;
import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.BookingAppointmentService.BookingRequestValues;
import com.booksy.booking.service.BookingAppointmentService.ServiceSnapshot;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/** FG-W5-11: a booking made through the open API. Same rules as the hub, no override. */
@Service
@RequiredArgsConstructor
public class ExternalBookingApiImpl implements ExternalBookingApi {

    private final JdbcTemplate jdbc;
    private final BookingAppointmentService appointments;
    private final BookingScheduleValidator scheduleValidator;
    private final BookingNotificationApi bookingNotifications;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private AppointmentTopics appointmentTopics;

    @Override
    @Transactional
    public UUID create(NewBooking b) {
        if (b.date() == null || b.startTime() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "date and startTime are required");
        }
        if (b.clientName() == null || b.clientName().isBlank() || b.clientName().length() > 255) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clientName is required (max 255 characters)");
        }
        if ((b.clientPhone() != null && b.clientPhone().length() > 50)
                || (b.notes() != null && b.notes().length() > 2000)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "clientPhone or notes is too long");
        }
        if (b.clientEmail() != null && !b.clientEmail().isBlank()
                && !b.clientEmail().matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid client email format");
        }

        // Same answer for a retry: the caller's key is already namespaced per API key.
        if (b.idempotencyKey() != null) {
            Appointment prior = appointments.findByIdempotencyKey(b.idempotencyKey());
            if (prior != null && prior.getBusinessId() == b.businessId()) return prior.getPublicId();
        }

        ServiceSnapshot snapshot = appointments.serviceSnapshot(b.businessId(), b.serviceId());
        if (snapshot == null) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown or inactive service");
        }
        Integer duration = jdbc.queryForObject(
                "SELECT COALESCE(duration, 60) FROM services WHERE id = ? AND business_id = ?",
                Integer.class, b.serviceId(), b.businessId());
        List<Boolean> staffActive = jdbc.queryForList(
                "SELECT COALESCE(is_active, true) FROM staff WHERE id = ? AND business_id = ?",
                Boolean.class, b.staffId(), b.businessId());
        if (staffActive.isEmpty() || !Boolean.TRUE.equals(staffActive.get(0))) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Unknown or inactive staff member");
        }
        LocalTime end = b.startTime().plusMinutes(duration == null ? 60 : duration);
        if (!b.startTime().isBefore(end)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "The booking would cross midnight, which is not supported");
        }
        LocalDateTime salonNow = SalonClock.nowAt(jdbc, b.businessId());
        LocalDate today = salonNow.toLocalDate();
        if (b.date().isBefore(today) || (b.date().isEqual(today) && b.startTime().isBefore(salonNow.toLocalTime()))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Cannot create bookings in the past");
        }

        List<BookingConflict> conflicts = new ArrayList<>(scheduleValidator.collect(
                b.businessId(), b.staffId(), b.date(), b.startTime(), end));
        BookingConflict notAssigned = scheduleValidator.staffServiceConflict(b.serviceId(), b.staffId());
        if (notAssigned != null) conflicts.add(notAssigned);
        conflicts.addAll(appointments.scheduleClashes(b.staffId(), b.date(), b.startTime(), end, b.serviceId(), null));
        if (!conflicts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, conflicts.get(0).detail());
        }

        Appointment a = new Appointment();
        a.setBusinessId(b.businessId());
        a.setStaffId(b.staffId());
        a.setServiceId(b.serviceId());
        a.setAppointmentDate(b.date());
        a.setStartTime(b.startTime());
        a.setEndTime(end);
        a.setStatus("CONFIRMED");
        a.setServiceName(snapshot.name());
        a.setPrice(appointments.staffPrice(b.serviceId(), b.staffId(), snapshot.price()));
        a.setClientName(b.clientName().trim());

        long id = appointments.insertIfSlotFree(a, new BookingRequestValues(null, b.startTime(), end, a.getPrice(),
                null, b.notes(), b.clientPhone(), b.clientEmail(), b.idempotencyKey()), LocalDateTime.now());
        a.setId(id);
        // The insert records every new booking as made in the hub; this one came through the API.
        jdbc.update("UPDATE appointments SET booking_source = 'api' WHERE id = ?", id);

        afterCommit(() -> {
            if (appointmentTopics != null) appointmentTopics.publish(a);
        });
        if (b.clientEmail() != null && !b.clientEmail().isBlank()) {
            String salon = name("businesses", b.businessId());
            String staff = name("staff", b.staffId());
            afterCommit(() -> bookingNotifications.bookingConfirmed(new BookingNotification(
                    id, b.clientEmail(), a.getClientName(), b.clientPhone(), a.getServiceName(), staff, salon,
                    a.getAppointmentDate(), a.getStartTime(), a.getEndTime(), a.getPrice(), a.getPreferredLocale())));
        }
        return a.getPublicId();
    }

    private String name(String table, long id) {
        try {
            List<String> n = jdbc.queryForList("SELECT name FROM " + table + " WHERE id = ?", String.class, id);
            return n.isEmpty() ? null : n.get(0);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        action.run();
                    } catch (RuntimeException ignored) { /* the booking is saved; a failed notice must not undo it */ }
                }
            });
        } else {
            action.run();
        }
    }
}

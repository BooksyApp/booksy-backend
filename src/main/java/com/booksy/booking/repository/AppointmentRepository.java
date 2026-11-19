package com.booksy.booking.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.booksy.booking.model.Appointment;

@Repository
public interface AppointmentRepository extends JpaRepository<Appointment, Long> {

    List<Appointment> findByBusinessIdAndAppointmentDate(long businessId, LocalDate date);

    @Query("SELECT a FROM Appointment a WHERE a.businessId = :businessId AND a.appointmentDate = :date AND a.status <> 'CANCELLED'")
    List<Appointment> findActiveByBusinessIdAndDate(@Param("businessId") long businessId, @Param("date") LocalDate date);

    @Query("SELECT a FROM Appointment a WHERE a.staffId = :staffId AND a.appointmentDate = :date AND a.status <> 'CANCELLED'")
    List<Appointment> findActiveByStaffIdAndDate(@Param("staffId") long staffId, @Param("date") LocalDate date);

    List<Appointment> findByClientEmailOrderByAppointmentDateDescStartTimeDesc(String clientEmail);

    /**
     * #241: appointments starting on {@code date} at or after {@code fromTime}, with no
     * reminder sent yet, not cancelled. A scheduled job runs this on a short window
     * (typically the next few minutes, once per run) rather than "the whole target day"
     * so a job that runs every 15 minutes doesn't reprocess the same day repeatedly —
     * the {@code reminder_sent} flag is the actual dedup; the time window just keeps
     * each run's result set small.
     */
    @Query("SELECT a FROM Appointment a WHERE a.appointmentDate = :date AND a.startTime >= :fromTime "
            + "AND a.startTime < :toTime AND a.reminderSent = false AND a.status <> 'CANCELLED' "
            + "AND (a.bookingSource IS NULL OR a.bookingSource <> 'import') "
            // FG-W3-01: a package visit is reminded once, through its lead segment.
            + "AND (a.packageServiceId IS NULL OR a.packageLead = true)")
    List<Appointment> findNeedingReminderOn(
            @Param("date") LocalDate date, @Param("fromTime") LocalTime fromTime, @Param("toTime") LocalTime toTime);

    /** #278: every not-yet-cancelled, not-yet-happened occurrence of a recurring series,
     * for "cancel remaining series" — past occurrences are left alone. */
    @Query("SELECT a FROM Appointment a WHERE a.seriesId = :seriesId AND a.clientEmail = :clientEmail "
            + "AND a.status <> 'CANCELLED' AND a.appointmentDate >= :onOrAfter")
    List<Appointment> findRemainingInSeries(
            @Param("seriesId") java.util.UUID seriesId,
            @Param("clientEmail") String clientEmail,
            @Param("onOrAfter") LocalDate onOrAfter);

    /**
     * #302: appointments still holding a slot under a required-but-unpaid deposit, whose
     * enforcement window expired {@code deposit_requested_at} ago. A NULL
     * {@code deposit_requested_at} counts as immediately expired — a stuck
     * PENDING_DEPOSIT row should never linger forever, and the two columns are always
     * written together by {@code CustomerBookingService.createDepositCheckout}. Already
     * cancelled rows are excluded so a cancelled booking is never re-picked.
     */
    @Query("SELECT a FROM Appointment a WHERE a.paymentStatus = 'PENDING_DEPOSIT' "
            + "AND (a.depositRequestedAt IS NULL OR a.depositRequestedAt < :before) "
            + "AND a.status <> 'CANCELLED'")
    List<Appointment> findUnpaidDepositsExpiredBefore(@Param("before") LocalDateTime before);
}

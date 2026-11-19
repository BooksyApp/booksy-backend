package com.booksy.booking.repository;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.booksy.booking.model.WaitlistEntry;

public interface WaitlistEntryRepository extends JpaRepository<WaitlistEntry, Long> {

    List<WaitlistEntry> findByClientEmailOrderByCreatedAtDesc(String clientEmail);

    /**
     * salon-hub #45: the waitlist could only ever be read by the customer who joined it.
     * A salon had no way to see who was waiting, so the feature was invisible to the
     * only people who could act on it.
     */
    List<WaitlistEntry> findByBusinessIdOrderByCreatedAtDesc(Long businessId);

    /**
     * #279: candidates to notify when a slot opens for (business, service, date) —
     * matches any staff (staffId null) or that exact staff member, still WAITING.
     */
    List<WaitlistEntry> findByBusinessIdAndServiceIdAndPreferredDateAndStatus(
            Long businessId, Long serviceId, LocalDate preferredDate, String status);

    /** Entries that can still take a freed slot (not yet booked or given up), oldest first. */
    List<WaitlistEntry> findByBusinessIdAndServiceIdAndPreferredDateAndStatusInOrderByCreatedAtAsc(
            Long businessId, Long serviceId, LocalDate preferredDate, java.util.Collection<String> statuses);

    /** Waitlist v2: entries asking for a date RANGE that contains {@code date}. */
    @org.springframework.data.jpa.repository.Query("SELECT e FROM WaitlistEntry e WHERE e.businessId = :businessId "
            + "AND e.serviceId = :serviceId AND e.preferredEndDate IS NOT NULL AND e.preferredDate <= :date "
            + "AND e.preferredEndDate >= :date AND e.status IN :statuses ORDER BY e.createdAt ASC")
    List<WaitlistEntry> findRangeCandidates(
            @org.springframework.data.repository.query.Param("businessId") Long businessId,
            @org.springframework.data.repository.query.Param("serviceId") Long serviceId,
            @org.springframework.data.repository.query.Param("date") LocalDate date,
            @org.springframework.data.repository.query.Param("statuses") java.util.Collection<String> statuses);

    /** Offers whose hold has run out. */
    List<WaitlistEntry> findByStatusAndHoldUntilBefore(String status, java.time.LocalDateTime before);
}

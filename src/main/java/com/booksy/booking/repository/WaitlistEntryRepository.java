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
}

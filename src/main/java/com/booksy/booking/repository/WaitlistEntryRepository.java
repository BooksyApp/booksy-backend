package com.booksy.booking.repository;

import java.time.LocalDate;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.booksy.booking.model.WaitlistEntry;

public interface WaitlistEntryRepository extends JpaRepository<WaitlistEntry, Long> {

    List<WaitlistEntry> findByClientEmailOrderByCreatedAtDesc(String clientEmail);

    /**
     * #279: candidates to notify when a slot opens for (business, service, date) —
     * matches any staff (staffId null) or that exact staff member, still WAITING.
     */
    List<WaitlistEntry> findByBusinessIdAndServiceIdAndPreferredDateAndStatus(
            Long businessId, Long serviceId, LocalDate preferredDate, String status);
}

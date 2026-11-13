package com.booksy.notification.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.booksy.notification.model.NotificationLog;

@Repository
public interface NotificationLogRepository extends JpaRepository<NotificationLog, Long> {

    List<NotificationLog> findByBookingId(Long bookingId);

    List<NotificationLog> findByStatus(String status);

    // #212: FAILED entries still eligible for a retry — under the attempt cap and not too old.
    List<NotificationLog> findByStatusAndAttemptsLessThanAndCreatedAtAfter(
            String status, int maxAttempts, java.time.LocalDateTime notBefore);

    // PENDING rows whose send never ran (the async task was lost) — picked up by the retry job.
    List<NotificationLog> findByStatusAndCreatedAtBetween(
            String status, java.time.LocalDateTime from, java.time.LocalDateTime to);

    // #211: has an equivalent notification for this booking already been sent recently?
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(n) FROM NotificationLog n " +
        "WHERE n.bookingId = :bookingId AND n.type = :type AND n.status IN ('SENT','SKIPPED') " +
        "AND n.createdAt > :since")
    long countRecentSent(@org.springframework.data.repository.query.Param("bookingId") Long bookingId,
                         @org.springframework.data.repository.query.Param("type") String type,
                         @org.springframework.data.repository.query.Param("since") java.time.LocalDateTime since);

    // #202: PII retention — delete rows older than the cutoff.
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("DELETE FROM NotificationLog n WHERE n.createdAt < :cutoff")
    int deleteOlderThan(@org.springframework.data.repository.query.Param("cutoff") java.time.LocalDateTime cutoff);
}

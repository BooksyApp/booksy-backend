package com.booksy.notification.repository;

import com.booksy.notification.model.NotificationLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface NotificationLogRepository extends JpaRepository<NotificationLog, Long> {

    List<NotificationLog> findByBookingId(Long bookingId);

    List<NotificationLog> findByStatus(String status);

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

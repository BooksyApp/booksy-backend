package com.booksy.booking.service;

import java.util.List;
import java.util.Map;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/**
 * Review R-5: the hub holds a multi-service visit's confirmation until its last service is
 * saved (visitPending). If the tab closed before that last POST, the saved services stand
 * but the customer was never told. A visit whose newest row is more than 10 minutes old,
 * still has a live service and has had no confirmation logged gets it now — listing what was
 * booked (the notification module builds one email per visit and dedupes per visit, so a
 * second sweep or a late original send cannot double it).
 */
@Component
public class HeldVisitConfirmationSweep {

    private static final Logger log = LoggerFactory.getLogger(HeldVisitConfirmationSweep.class);

    static final String SQL = "SELECT DISTINCT ON (a.visit_id) a.id, a.client_email, a.client_name, a.client_phone, "
            + "a.service_name, a.appointment_date, a.start_time, a.end_time, a.price, a.preferred_locale "
            + "FROM appointments a WHERE a.visit_id IS NOT NULL AND a.status NOT IN ('CANCELLED', 'PENDING') "
            + "AND a.client_email IS NOT NULL AND a.client_email <> '' "
            + "AND a.created_at > NOW() - INTERVAL '24 hours' "
            + "AND NOT EXISTS (SELECT 1 FROM appointments v WHERE v.visit_id = a.visit_id "
            + "    AND v.created_at > NOW() - INTERVAL '10 minutes') "
            + "AND NOT EXISTS (SELECT 1 FROM notification_log n JOIN appointments v ON v.id = n.booking_id "
            + "    WHERE v.visit_id = a.visit_id AND n.type = 'BOOKING_CONFIRMED') "
            + "ORDER BY a.visit_id, a.start_time DESC, a.id DESC LIMIT 100";

    private final JdbcTemplate jdbc;
    private final BookingNotificationApi notifications;
    private final ConsentFormService consentForms;

    public HeldVisitConfirmationSweep(JdbcTemplate jdbc, BookingNotificationApi notifications,
                                      ConsentFormService consentForms) {
        this.jdbc = jdbc;
        this.notifications = notifications;
        this.consentForms = consentForms;
    }

    @Scheduled(fixedDelayString = "${booking.held-visit-sweep-ms:300000}", initialDelay = 120000)
    @SchedulerLock(name = "heldVisitConfirmations", lockAtMostFor = "PT10M", lockAtLeastFor = "PT2M")
    public void sweep() {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList(SQL);
        } catch (RuntimeException e) {
            log.warn("Held visit confirmation sweep failed: {}", e.toString());
            return;
        }
        for (Map<String, Object> r : rows) {
            try {
                long id = ((Number) r.get("id")).longValue();
                notifications.bookingConfirmed(new BookingNotification(
                        id, (String) r.get("client_email"),
                        (String) r.get("client_name"), (String) r.get("client_phone"),
                        (String) r.get("service_name"), null, null,
                        toDate(r.get("appointment_date")), toTime(r.get("start_time")), toTime(r.get("end_time")),
                        r.get("price") instanceof java.math.BigDecimal b ? b : null,
                        (String) r.get("preferred_locale"), null, null,
                        consentForms == null ? null : consentForms.fillLinkForAppointment(id)));
                log.info("Sent the held confirmation for visit booking {}", r.get("id"));
            } catch (RuntimeException e) {
                log.warn("Held confirmation for booking {} failed: {}", r.get("id"), e.toString());
            }
        }
    }

    private static java.time.LocalDate toDate(Object o) {
        return o instanceof java.sql.Date d ? d.toLocalDate() : o instanceof java.time.LocalDate l ? l : null;
    }

    private static java.time.LocalTime toTime(Object o) {
        return o instanceof java.sql.Time t ? t.toLocalTime() : o instanceof java.time.LocalTime l ? l : null;
    }
}

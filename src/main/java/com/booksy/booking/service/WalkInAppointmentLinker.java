package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.booking.dto.SaleItemRequest;
import com.booksy.booking.dto.SaleRequest;

/**
 * #458: AnalyticsService reads revenue/booking counts exclusively from
 * {@code appointments} — a walk-in Quick Sale (no {@code appointmentId} from the
 * client) used to leave {@code sales.appointment_id} NULL forever, making that
 * revenue invisible to every analytics view except the one that queries
 * {@code sales} directly. {@link SalesService#create} calls
 * {@link #tryCreateLinkedAppointment} to give every walk-in a lightweight,
 * already-COMPLETED appointment row instead.
 *
 * <p>This lives in its OWN {@code @Transactional(REQUIRES_NEW)} method, in its own
 * Spring bean, rather than being a private method inline in {@code SalesService}.
 * A first version tried the latter with a try/catch around the insert — which
 * looked safe (the Java exception never escaped) but wasn't: a Postgres error
 * (e.g. the {@code no_overlap_booking} exclusion, or a stale {@code business_id})
 * marks the whole physical connection/transaction "aborted" until it is rolled
 * back, and merely catching the Java exception does nothing to undo that — the
 * very next statement on that same connection (the actual {@code sales} INSERT)
 * then failed too with "current transaction is aborted", caught live by CI's
 * Testcontainers-backed {@code SalesControllerTest} (mocked-JdbcTemplate unit
 * tests can't see real Postgres transaction-abort semantics at all). Running this
 * in a separate REQUIRES_NEW transaction gives it its own physical connection: if
 * it fails, only that connection's transaction rolls back — the caller's
 * transaction (and the sale it's about to insert) is never touched.
 */
@Service
public class WalkInAppointmentLinker {

    private final JdbcTemplate jdbc;

    public WalkInAppointmentLinker(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Let any failure propagate (no try/catch here) — that's what tells Spring's
     * transactional advice to roll back THIS method's own REQUIRES_NEW transaction
     * rather than trying (and failing) to commit an aborted one. The caller
     * ({@link SalesService#create}) is responsible for catching whatever comes out
     * of calling this and falling back to a {@code null} appointment id.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long tryCreateLinkedAppointment(int businessId, SaleRequest req, List<SaleItemRequest> items,
            String saleDate, String saleTime, BigDecimal total) {
        SaleItemRequest first = items.isEmpty() ? null : items.get(0);
        int durationMinutes = items.stream().mapToInt(i -> parseDurationMinutes(i.duration())).sum();
        return tryCreateLinkedAppointment(businessId,
                toIntOrNull(req.staffId()), toIntOrNull(req.clientId()),
                req.clientName(), req.clientPhone(), req.clientEmail(),
                first != null ? toIntOrNull(first.serviceId()) : null,
                first != null ? first.serviceName() : null,
                durationMinutes, saleDate, saleTime, total);
    }

    /**
     * #38: the same walk-in linking, reachable without the SaleRequest DTO.
     * {@code PaymentConfirmationService} (the POS-confirm path) works from a raw request
     * map, so it could not call the typed overload above and ended up writing sales with
     * {@code appointment_id = NULL} — the two sale-creation paths produced structurally
     * different rows. Both now route through this.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long tryCreateLinkedAppointment(int businessId, Integer staffId, Integer clientId,
            String clientName, String clientPhone, String clientEmail,
            Integer firstServiceId, String firstServiceName, int itemDurationMinutes,
            String saleDate, String saleTime, BigDecimal total) {
        int durationMinutes = itemDurationMinutes;
        if (durationMinutes <= 0) durationMinutes = 30;   // no known duration — a sensible walk-in default

        LocalTime start = LocalTime.parse(saleTime);
        LocalTime end = start.plusMinutes(durationMinutes);
        if (!end.isAfter(start)) end = LocalTime.of(23, 59);   // wrapped past midnight — clamp, don't violate chk_time_order

        return jdbc.queryForObject(
                "INSERT INTO appointments (business_id, staff_id, client_id, service_id, appointment_date, " +
                "start_time, end_time, status, payment_status, service_name, client_name, client_phone, " +
                "client_email, price, notes, created_at, updated_at, booking_source) " +
                "VALUES (?,?,?,?,?::date,?,?,'COMPLETED','PAID',?,?,?,?,?,?,NOW(),NOW(),'hub') RETURNING id",
                Long.class,
                businessId, staffId, clientId,
                firstServiceId,
                saleDate, java.sql.Time.valueOf(start), java.sql.Time.valueOf(end),
                firstServiceName != null ? firstServiceName : "Walk-in sale",
                clientName, clientPhone, clientEmail,
                total, "Auto-created for walk-in Quick Sale (#458)");
    }

    private static int parseDurationMinutes(String duration) {
        if (duration == null) return 0;
        try { return Integer.parseInt(duration.replaceAll("[^0-9]", "")); } catch (NumberFormatException e) { return 0; }
    }

    private static Integer toIntOrNull(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.intValue() == 0 ? null : n.intValue();
        try {
            int i = Integer.parseInt(v.toString());
            return i == 0 ? null : i;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

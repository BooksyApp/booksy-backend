package com.booksy.business.records;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The one piece of paper every salon still wants at the front desk.
 *
 * <p>Screens go to sleep, phones get taken into the back, and the person on reception
 * wants to see the whole day without touching anything. This is that day, in one request,
 * with the things a printed sheet has to carry: who is in, at what time, with whom, what
 * they are having, what they owe, and any allergy that must not be missed.
 */
@Service
public class DaySheetService {

    private final JdbcTemplate jdbc;

    public DaySheetService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, Object> forDate(long businessId, LocalDate date) {
        return forDate(businessId, date, null);
    }

    /** The day, limited to one team member's appointments when {@code staffId} is set. */
    public Map<String, Object> forDate(long businessId, LocalDate date, @org.springframework.lang.Nullable Long staffId) {
        String own = staffId == null ? "" : " AND a.staff_id = " + staffId;
        String ownTotals = staffId == null ? "" : " AND staff_id = " + staffId;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", date);
        out.put("business", jdbc.queryForMap(
                "SELECT name, address, phone FROM businesses WHERE id = ?", businessId));

        out.put("appointments", jdbc.queryForList(
                "SELECT a.public_id AS id, a.start_time, a.end_time, a.service_name, a.client_name, a.client_phone, "
                + "a.price, a.status, a.payment_status, a.deposit_paid, a.deposit_amount, a.notes, "
                + "s.name AS staff_name, "
                // The one note that must reach the person holding the paper.
                + "(SELECT n.body FROM client_notes n WHERE n.client_id = a.client_id "
                + " AND n.kind = 'ALLERGY' ORDER BY n.created_at DESC LIMIT 1) AS allergy "
                + "FROM appointments a LEFT JOIN staff s ON s.id = a.staff_id "
                + "WHERE a.business_id = ? AND a.appointment_date = ? AND a.status <> 'CANCELLED'" + own + " "
                + "ORDER BY a.start_time, s.name", businessId, date));

        out.put("working", jdbc.queryForList(
                "SELECT s.id, s.name, sh.start_time, sh.end_time "
                + "FROM staff s LEFT JOIN shifts sh ON sh.staff_id = s.id AND sh.shift_date = ? "
                + "WHERE s.business_id = ? AND COALESCE(s.is_active, TRUE) ORDER BY s.name",
                date, businessId));

        out.put("totals", jdbc.queryForMap(
                "SELECT COUNT(*) AS bookings, "
                + "COALESCE(SUM(price), 0) AS expected, "
                + "COUNT(*) FILTER (WHERE payment_status = 'PAID') AS already_paid "
                + "FROM appointments WHERE business_id = ? AND appointment_date = ? AND status <> 'CANCELLED'" + ownTotals,
                businessId, date));

        return out;
    }
}

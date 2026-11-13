package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * One client's history at one salon.
 *
 * A salon can read what happened between it and this person and nothing else: the query
 * is scoped by business_id, so a client who also goes elsewhere does not bring those
 * visits with them. Read-only by design — a salon does not own the client's record, only
 * its own dealings with them.
 */
@RestController
@RequiredArgsConstructor
public class BusinessClientHistoryController {

    private final JdbcTemplate jdbc;

    @GetMapping("/api/businesses/{businessId}/clients/{clientId}/appointments")
    public List<Map<String, Object>> appointments(@PathVariable long businessId, @PathVariable long clientId) {
        return jdbc.queryForList(
                "SELECT a.public_id AS id, a.appointment_date, a.start_time, a.end_time, a.status, a.payment_status, "
                + "a.price, a.notes, s.name AS service_name, st.name AS staff_name "
                + "FROM appointments a "
                + "LEFT JOIN services s ON s.id = a.service_id "
                + "LEFT JOIN staff st ON st.id = a.staff_id "
                + "WHERE a.business_id = ? AND (a.client_id = ? OR LOWER(a.client_email) = "
                + "  (SELECT LOWER(email) FROM clients WHERE id = ?)) "
                + "ORDER BY a.appointment_date DESC, a.start_time DESC LIMIT 200",
                businessId, clientId, clientId);
    }
}

package com.booksy.business.controller;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * FG-W4-11: the salon's own switch for marketplace promotion. A free flag, not a purchase: a
 * promoted salon carries the "Reklam" mark and wins ties in the name search. The daily count
 * is the bookings that came in through the marketplace, the last 14 days, zeros included.
 */
@RestController
@RequiredArgsConstructor
public class MarketplacePromotionController {

    private static final int DAYS = 14;

    private final JdbcTemplate jdbc;

    @GetMapping("/api/businesses/{businessId}/marketplace-promotion")
    public Map<String, Object> status(@PathVariable long businessId) {
        Boolean promoted = jdbc.queryForObject("SELECT is_promoted FROM businesses WHERE id = ?", Boolean.class, businessId);
        LocalDate from = LocalDate.now().minusDays(DAYS - 1);
        Map<LocalDate, Integer> counts = new java.util.HashMap<>();
        jdbc.query("SELECT appointment_date, COUNT(*) AS bookings FROM appointments "
                        + "WHERE business_id = ? AND booking_source = 'web_marketplace' AND status != 'CANCELLED' "
                        + "AND appointment_date >= ? GROUP BY appointment_date",
                rs -> {
                    counts.put(rs.getDate("appointment_date").toLocalDate(), rs.getInt("bookings"));
                }, businessId, from);
        List<Map<String, Object>> daily = new ArrayList<>();
        for (LocalDate day = from; !day.isAfter(LocalDate.now()); day = day.plusDays(1)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("date", day.toString());
            row.put("bookings", counts.getOrDefault(day, 0));
            daily.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("promoted", Boolean.TRUE.equals(promoted));
        out.put("daily", daily);
        return out;
    }

    @PutMapping("/api/businesses/{businessId}/marketplace-promotion")
    public Map<String, Object> update(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        jdbc.update("UPDATE businesses SET is_promoted = ? WHERE id = ?", Boolean.TRUE.equals(body.get("promoted")), businessId);
        return status(businessId);
    }
}

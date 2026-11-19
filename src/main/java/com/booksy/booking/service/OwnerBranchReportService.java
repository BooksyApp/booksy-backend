package com.booksy.booking.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * FG-W5-09: the owner's salons ("branches" are simply further salons on the same account)
 * side by side for one period. Every number comes from the existing per-salon analytics
 * queries in {@link AnalyticsService}; nothing is recomputed here. The salon list is
 * always taken from the verified owner id, so one owner never sees another owner's salons.
 */
@Service
public class OwnerBranchReportService {

    private final JdbcTemplate jdbc;
    private final AnalyticsService analytics;

    public OwnerBranchReportService(JdbcTemplate jdbc, AnalyticsService analytics) {
        this.jdbc = jdbc;
        this.analytics = analytics;
    }

    public List<Map<String, Object>> compare(long ownerUserId, LocalDate startDate, LocalDate endDate, String timezone) {
        List<Map<String, Object>> salons = jdbc.queryForList(
                "SELECT id, name FROM businesses WHERE owner_id = ? ORDER BY created_at, id", ownerUserId);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> s : salons) {
            int id = ((Number) s.get("id")).intValue();
            Map<String, Object> overview = analytics.getOverview(id, startDate, endDate, timezone);
            Map<String, Object> bookings = analytics.getBookings(id, startDate, endDate, timezone);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("name", s.get("name"));
            row.put("revenue", overview.get("totalRevenue"));
            row.put("bookings", overview.get("totalBookings"));
            row.put("cancellations", bookings.get("cancelledBookings"));
            row.put("noShows", bookings.get("noShowBookings"));
            row.put("newClients", overview.get("newClients"));
            row.put("averageTicket", overview.get("averageTicket"));
            rows.add(row);
        }
        return rows;
    }
}

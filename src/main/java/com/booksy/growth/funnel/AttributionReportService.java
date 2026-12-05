package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Which channel brings people: one row per (channel, medium, campaign) of the visitors' FIRST touch, with the
 * distinct anonymous browsers that reached each stage. Counts only. A visitor is counted in the row of the
 * link they arrived with, so a sign-up or a booking made days later still belongs to that channel.
 */
@Service
public class AttributionReportService {

    private final JdbcTemplate jdbc;

    public AttributionReportService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> sources(LocalDate from, LocalDate to, boolean includeTest) {
        LocalDate today = LocalDate.now(FunnelReportService.ZONE);
        if (to == null) to = today;
        if (from == null) from = to.minusDays(29);
        if (from.isAfter(to)) throw new IllegalArgumentException("from is after to");
        if (from.plusDays(FunnelReportService.MAX_DAYS).isBefore(to)) throw new IllegalArgumentException("range is longer than " + FunnelReportService.MAX_DAYS + " days");
        Timestamp start = utc(from);
        Timestamp end = utc(to.plusDays(1));
        String tail = AttributionSql.originTail(includeTest);
        String channel = AttributionSql.channel("ft.src", "ft.medium", "ft.link_code");
        String sql = "WITH " + AttributionSql.firstTouchCte(tail) + ", st AS ("
                + "SELECT e.anon_id, BOOL_OR(e.event = 'salon_view') AS sv, BOOL_OR(e.event = 'signup_done') AS su, "
                + "BOOL_OR(e.event = 'booking_created') AS bk FROM funnel_events e "
                + "WHERE e.app = '" + AttributionSql.CUSTOMER_APP + "' AND e.created_at >= ? AND e.created_at < ?" + tail
                + " GROUP BY e.anon_id) "
                + "SELECT " + channel + " AS ch, COALESCE(NULLIF(LOWER(ft.medium), ''), '') AS medium, "
                + "COALESCE(NULLIF(LOWER(ft.campaign), ''), '') AS campaign, COUNT(*) AS visitors, "
                + "COUNT(*) FILTER (WHERE st.sv) AS salon_views, COUNT(*) FILTER (WHERE st.su) AS signups, "
                + "COUNT(*) FILTER (WHERE st.bk) AS bookings "
                + "FROM ft JOIN st ON st.anon_id = ft.anon_id GROUP BY 1, 2, 3 ORDER BY visitors DESC, ch, medium, campaign";
        List<Map<String, Object>> out = new ArrayList<>();
        jdbc.query(sql, rs -> {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("source", rs.getString("ch"));
            r.put("medium", rs.getString("medium"));
            r.put("campaign", rs.getString("campaign"));
            r.put("visitors", rs.getLong("visitors"));
            r.put("salonViews", rs.getLong("salon_views"));
            r.put("signups", rs.getLong("signups"));
            r.put("bookings", rs.getLong("bookings"));
            out.add(r);
        }, start, end, start, end);
        return out;
    }

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(FunnelReportService.ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }
}

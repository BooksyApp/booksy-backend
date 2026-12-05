package com.booksy.growth.funnel;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Visits by weekday x hour (Asia/Baku): distinct anonymous browsers per cell, real traffic only unless includeTest. */
@Service
public class AnalyticsRhythmService {

    static final int MAX_DAYS = 366;

    private final JdbcTemplate jdbc;

    public AnalyticsRhythmService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** {cells:[{weekday:1..7 (Mon=1), hour:0..23, visits}]}; only cells with visits are listed. */
    public Map<String, Object> rhythm(LocalDate from, LocalDate to, boolean includeTest) {
        LocalDate t = to == null ? LocalDate.now(java.time.ZoneId.of("Asia/Baku")) : to;
        LocalDate f = from == null ? t.minusDays(29) : from;
        if (t.isBefore(f)) throw new IllegalArgumentException("to tarixi from-dan əvvəl ola bilməz");
        if (java.time.temporal.ChronoUnit.DAYS.between(f, t) + 1 > MAX_DAYS) {
            throw new IllegalArgumentException("Ən çox " + MAX_DAYS + " gün seçmək olar");
        }
        // created_at is stored as UTC wall time; convert to Baku before taking weekday/hour; from/to are Baku days.
        String sql = "SELECT EXTRACT(ISODOW FROM b)::int AS weekday, EXTRACT(HOUR FROM b)::int AS hour, "
                + "COUNT(DISTINCT anon_id) AS visits FROM ("
                + "SELECT anon_id, (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku' AS b FROM funnel_events "
                + "WHERE anon_id IS NOT NULL AND created_at >= ?::date - 1 AND created_at < ?::date + 2 "
                + (includeTest ? "" : "AND (origin IS NULL OR origin NOT IN ('GOOGLE', 'APPLE', 'TEST')) ")
                + ") x WHERE b >= ?::date AND b < (?::date + 1) GROUP BY 1, 2 ORDER BY 1, 2";
        List<Map<String, Object>> cells = jdbc.query(sql, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("weekday", rs.getInt("weekday"));
            m.put("hour", rs.getInt("hour"));
            m.put("visits", rs.getInt("visits"));
            return m;
        }, java.sql.Date.valueOf(f), java.sql.Date.valueOf(t), java.sql.Date.valueOf(f), java.sql.Date.valueOf(t));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cells", new ArrayList<>(cells));
        return out;
    }
}

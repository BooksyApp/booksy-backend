package com.booksy.business.service;

import java.sql.Time;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.platform.storage.ImageStorage;

/**
 * The extras a salon card needs and the directory list did not carry: whether the salon is open
 * right now (Asia/Baku, from the weekly hours and closures), when it closes or next opens, its
 * top services, up to three photos and this week's bookings. Every query is batched by salon id
 * and a failing one leaves its field empty rather than failing the list.
 */
final class SalonCardExtras {

    static final ZoneId MARKET = ZoneId.of("Asia/Baku");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm");

    record Extras(boolean openNow, String opensAt, String opensOn, String nextOpenAt, String closesAt,
                  List<String> topServices, List<String> photos, int weeklyBookings) {
        static Extras empty() {
            return new Extras(false, null, null, null, null, List.of(), List.of(), 0);
        }
    }

    /** One day's opening window; {@code start}/{@code end} null means closed. */
    record Window(LocalTime start, LocalTime end) {
        boolean closed() { return start == null || end == null; }
    }

    private SalonCardExtras() {}

    // ------------------------------------------------------------------ hours (pure)

    /** Result of {@link #state}: open now + closing time, or the next opening. */
    record OpenState(boolean open, String closesAt, String opensAt, String opensOn, String nextOpenAt) {}

    interface Week {
        /** The window of a calendar date: a closure or custom-hours exception beats the weekly row. */
        Window on(LocalDate date);
    }

    static OpenState state(Week week, ZonedDateTime now) {
        LocalDate today = now.toLocalDate();
        LocalTime t = now.toLocalTime();
        Window w = week.on(today);
        if (!w.closed()) {
            boolean overnight = w.start().isAfter(w.end());
            boolean open = overnight ? (!t.isBefore(w.start()) || !t.isAfter(w.end()))
                    : (!t.isBefore(w.start()) && !t.isAfter(w.end()));
            if (open) return new OpenState(true, w.end().format(HHMM), null, null, null);
            if (t.isBefore(w.start())) {
                return new OpenState(false, null, w.start().format(HHMM), null, today.atTime(w.start()).toString());
            }
        } else {
            // A night shift that began yesterday and runs past midnight still covers the small hours.
            Window y = week.on(today.minusDays(1));
            if (!y.closed() && y.start().isAfter(y.end()) && !t.isAfter(y.end())) {
                return new OpenState(true, y.end().format(HHMM), null, null, null);
            }
        }
        for (int i = 1; i <= 7; i++) {
            LocalDate d = today.plusDays(i);
            Window n = week.on(d);
            if (!n.closed()) {
                return new OpenState(false, null, n.start().format(HHMM), d.toString(), d.atTime(n.start()).toString());
            }
        }
        return new OpenState(false, null, null, null, null);
    }

    // ---------------------------------------------------------------------- loading

    static Map<Long, Extras> load(JdbcTemplate jdbc, Collection<Long> ids, List<Map<String, Object>> services,
                                  ZonedDateTime now) {
        Map<Long, Extras> out = new HashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        Long[] arr = ids.toArray(new Long[0]);

        Map<Long, Map<DayOfWeek, Window>> weekly = new HashMap<>();
        Map<Long, List<Object[]>> exceptions = new HashMap<>();
        LocalDate today = now.toLocalDate();
        try {
            jdbc.query(con -> {
                var ps = con.prepareStatement("SELECT business_id, day_of_week, start_time, end_time FROM business_hours"
                        + " WHERE business_id = ANY(?) AND COALESCE(is_enabled, TRUE)"
                        + " AND start_time IS NOT NULL AND end_time IS NOT NULL");
                ps.setArray(1, con.createArrayOf("bigint", arr));
                return ps;
            }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                try {
                    DayOfWeek d = DayOfWeek.valueOf(rs.getString(2).trim().toUpperCase(java.util.Locale.ROOT));
                    Time s = rs.getTime(3);
                    Time e = rs.getTime(4);
                    weekly.computeIfAbsent(rs.getLong(1), k -> new HashMap<>())
                            .put(d, new Window(s.toLocalTime(), e.toLocalTime()));
                } catch (IllegalArgumentException ignored) {
                    // an unreadable weekday is a closed day
                }
            });
            jdbc.query(con -> {
                var ps = con.prepareStatement("SELECT business_id, start_date, end_date, is_closed, open_time, close_time"
                        + " FROM business_hours_exceptions WHERE business_id = ANY(?) AND end_date >= ? AND start_date <= ?");
                ps.setArray(1, con.createArrayOf("bigint", arr));
                ps.setObject(2, today.minusDays(1));
                ps.setObject(3, today.plusDays(8));
                return ps;
            }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> exceptions
                    .computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
                    .add(new Object[] {rs.getDate(2).toLocalDate(), rs.getDate(3).toLocalDate(), rs.getBoolean(4),
                            rs.getTime(5) == null ? null : rs.getTime(5).toLocalTime(),
                            rs.getTime(6) == null ? null : rs.getTime(6).toLocalTime()}));
        } catch (DataAccessException e) {
            // hours unreadable: every card says closed with no times rather than the list failing
        }

        Map<Long, Integer> weeklyBookings = new HashMap<>();
        Map<Long, Map<Long, Integer>> byService = new HashMap<>();
        try {
            jdbc.query(con -> {
                var ps = con.prepareStatement("SELECT business_id, COUNT(*) FROM appointments WHERE business_id = ANY(?)"
                        + " AND appointment_date >= CURRENT_DATE - 7 AND status <> 'CANCELLED' GROUP BY business_id");
                ps.setArray(1, con.createArrayOf("bigint", arr));
                return ps;
            }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> weeklyBookings.put(rs.getLong(1), rs.getInt(2)));
            jdbc.query(con -> {
                var ps = con.prepareStatement("SELECT business_id, service_id, COUNT(*) FROM appointments"
                        + " WHERE business_id = ANY(?) AND appointment_date >= CURRENT_DATE - 30 AND status <> 'CANCELLED'"
                        + " AND service_id IS NOT NULL GROUP BY business_id, service_id");
                ps.setArray(1, con.createArrayOf("bigint", arr));
                return ps;
            }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> byService
                    .computeIfAbsent(rs.getLong(1), k -> new HashMap<>()).put(rs.getLong(2), rs.getInt(3)));
        } catch (DataAccessException e) {
            // counts unreadable: zero and no ranking
        }

        Map<Long, List<String>> photos = new HashMap<>();
        try {
            // Gallery first, then approved looks: the salon's own order, then its finished work.
            jdbc.query(con -> {
                var ps = con.prepareStatement("SELECT business_id, upload_id FROM ("
                        + " SELECT business_id, upload_id, 0 AS src, position AS pos, id FROM business_photos"
                        + "  WHERE business_id = ANY(?)"
                        + " UNION ALL SELECT business_id, upload_id, 1 AS src, 0 AS pos, id FROM looks"
                        + "  WHERE business_id = ANY(?) AND status = 'APPROVED') u ORDER BY business_id, src, pos, id");
                ps.setArray(1, con.createArrayOf("bigint", arr));
                ps.setArray(2, con.createArrayOf("bigint", arr));
                return ps;
            }, (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                List<String> l = photos.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>());
                if (l.size() < 3) l.add(ImageStorage.urlOf(rs.getObject(2, UUID.class)));
            });
        } catch (DataAccessException e) {
            // no extra photos; the cover still shows
        }

        Map<Long, List<Map<String, Object>>> svcByBiz = new HashMap<>();
        for (Map<String, Object> s : services) {
            svcByBiz.computeIfAbsent(((Number) s.get("business_id")).longValue(), k -> new ArrayList<>()).add(s);
        }

        for (Long id : ids) {
            Map<DayOfWeek, Window> w = weekly.getOrDefault(id, Map.of());
            List<Object[]> ex = exceptions.getOrDefault(id, List.of());
            Week week = date -> {
                for (Object[] x : ex) {
                    if (!date.isBefore((LocalDate) x[0]) && !date.isAfter((LocalDate) x[1])) {
                        boolean closed = (Boolean) x[2];
                        if (closed) return new Window(null, null);
                        if (x[3] != null && x[4] != null) return new Window((LocalTime) x[3], (LocalTime) x[4]);
                    }
                }
                return w.getOrDefault(date.getDayOfWeek(), new Window(null, null));
            };
            OpenState st = state(week, now);
            Map<Long, Integer> counts = byService.getOrDefault(id, Map.of());
            List<String> top = new ArrayList<>(new LinkedHashSet<>(svcByBiz.getOrDefault(id, List.of()).stream()
                    .sorted((a, b) -> {
                        int ca = counts.getOrDefault(((Number) a.get("id")).longValue(), 0);
                        int cb = counts.getOrDefault(((Number) b.get("id")).longValue(), 0);
                        return cb != ca ? Integer.compare(cb, ca)
                                : Long.compare(((Number) a.get("id")).longValue(), ((Number) b.get("id")).longValue());
                    })
                    .map(s -> String.valueOf(s.get("name")).trim())
                    .filter(n -> !n.isEmpty() && !n.equals("null"))
                    .limit(3).toList()));
            out.put(id, new Extras(st.open(), st.opensAt(), st.opensOn(), st.nextOpenAt(), st.closesAt(), top,
                    photos.getOrDefault(id, List.of()), weeklyBookings.getOrDefault(id, 0)));
        }
        return out;
    }
}

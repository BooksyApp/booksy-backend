package com.booksy.platform.analytics.v2;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Shared plumbing of the v2 services: 60 s cache, the response envelope with compare, small query helpers. */
@Component
public class V2Support {

    static final long TTL_MS = 60_000;

    private record Cached(long at, Object value) {}

    private final Map<String, Cached> cache = new ConcurrentHashMap<>();
    final JdbcTemplate jdbc;

    public V2Support(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @SuppressWarnings("unchecked")
    <T> T cached(String key, Supplier<T> load) {
        long now = System.currentTimeMillis();
        Cached c = cache.get(key);
        if (c != null && now - c.at() < TTL_MS) return (T) c.value();
        T v = load.get();
        if (cache.size() > 400) cache.clear();
        cache.put(key, new Cached(now, v));
        return v;
    }

    /**
     * {from,to,timezone,definition,data,previous?,notes?}. {@code previous} is the same function over the equal
     * window before, only when compare=true. Cached per (key, window).
     */
    Map<String, Object> respond(String key, V2Window w, String definition, Function<V2Window, Object> data, List<String> notes) {
        return cached(key + "|" + w.key(), () -> {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("from", w.from().toString());
            out.put("to", w.to().toString());
            out.put("timezone", "Asia/Baku");
            out.put("definition", definition);
            out.put("data", data.apply(w));
            if (w.compare()) out.put("previous", data.apply(w.previous()));
            if (notes != null && !notes.isEmpty()) out.put("notes", notes);
            return out;
        });
    }

    Map<String, Object> respond(String key, V2Window w, String definition, Function<V2Window, Object> data) {
        return respond(key, w, definition, data, null);
    }

    static Date sqlDate(LocalDate d) {
        return Date.valueOf(d);
    }

    static long num(Object o) {
        return o instanceof Number n ? n.longValue() : 0L;
    }

    static Double dbl(Object o) {
        return o instanceof Number n ? n.doubleValue() : null;
    }

    static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    /** Count series filled over every bucket: query rows must be (t date, values...). */
    List<Map<String, Object>> countSeries(V2Window w, String sql, String[] cols, Object... args) {
        Map<LocalDate, long[]> byT = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            long[] v = new long[cols.length];
            for (int i = 0; i < cols.length; i++) v[i] = rs.getLong(i + 2);
            byT.put(rs.getDate(1).toLocalDate(), v);
        }, args);
        List<Map<String, Object>> out = new ArrayList<>();
        for (LocalDate t : w.buckets()) {
            long[] v = byT.getOrDefault(t, new long[cols.length]);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("t", t.toString());
            for (int i = 0; i < cols.length; i++) m.put(cols[i], v[i]);
            out.add(m);
        }
        return out;
    }
}

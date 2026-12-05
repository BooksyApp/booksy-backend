package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The customer funnel of the public site (landing, search, salon page, slot, checkout, booking), per Baku day.
 * Every number is a count of distinct anonymous browsers (anon_id), never a person. "serverdə təsdiqlənib" is the
 * number of appointments the server itself stored from the customer booking sources in the same range.
 */
@Service
public class CustomerFunnelReportService {

    static final String CUSTOMER_SOURCES = "('web', 'web_marketplace', 'web_link', 'qr', 'widget', 'app_ios', 'app_android')";
    static final String CONFIRMED_LABEL = "serverdə təsdiqlənib";

    private final JdbcTemplate jdbc;

    public CustomerFunnelReportService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String day(String col) {
        return "((" + col + " AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date";
    }

    private record Counts(long count, long unique, Map<LocalDate, Long> daily) {}

    public Map<String, Object> report(LocalDate from, LocalDate to, String source, boolean includeTest) {
        return report(from, to, source, null, null, includeTest);
    }

    /**
     * {@code source}: channel (instagram, whatsapp, qr, google, direct, other); {@code link}: short-link code;
     * {@code campaign}: utm campaign tag. They narrow the visitors by first touch and combine with AND.
     */
    public Map<String, Object> report(LocalDate from, LocalDate to, String source, String link, String campaign, boolean includeTest) {
        return report(from, to, source, link, campaign, null, includeTest);
    }

    /** {@code platform}: web | ios | android | all (default all): which customer apps' events are counted. */
    public Map<String, Object> report(LocalDate from, LocalDate to, String source, String link, String campaign,
            String platform, boolean includeTest) {
        String appCond = AttributionSql.appCondition(platform);
        String platformF = platform == null || platform.isBlank() ? "all" : platform.trim().toLowerCase();
        LocalDate today = LocalDate.now(FunnelReportService.ZONE);
        if (to == null) to = today;
        if (from == null) from = to.minusDays(6);
        if (from.isAfter(to)) throw new IllegalArgumentException("from is after to");
        if (from.plusDays(FunnelReportService.MAX_DAYS).isBefore(to)) throw new IllegalArgumentException("range is longer than " + FunnelReportService.MAX_DAYS + " days");
        String sourceF = source == null || source.isBlank() ? null : source.trim().toLowerCase();
        if (sourceF != null && !AttributionSql.CHANNELS.contains(sourceF)) throw new IllegalArgumentException("unknown source");

        String linkF = link == null || link.isBlank() ? null : link.trim().toLowerCase();
        if (linkF != null && !linkF.matches("[a-z0-9]{6,8}")) throw new IllegalArgumentException("unknown link");
        String campaignF = campaign == null || campaign.isBlank() ? null : campaign.trim().toLowerCase();
        if (campaignF != null && !campaignF.matches("[a-z0-9][a-z0-9_.\\-]{0,63}")) throw new IllegalArgumentException("unknown campaign");
        boolean filtered = sourceF != null || linkF != null || campaignF != null;

        Timestamp start = utc(from);
        Timestamp end = utc(to.plusDays(1));
        String tail = AttributionSql.originTail(includeTest);
        String channel = AttributionSql.channel("ft.src", "ft.medium", "ft.link_code");

        // 1) per event: totals and per day
        StringBuilder sql = new StringBuilder("WITH " + AttributionSql.firstTouchCte(tail, appCond) + " "
                + "SELECT ev.event, ev.d, GROUPING(ev.d) AS total, COUNT(*) AS c, COUNT(DISTINCT ev.anon_id) AS u FROM ("
                + "SELECT e.event, e.anon_id, " + day("e.created_at") + " AS d FROM funnel_events e "
                + "WHERE " + appCond + " AND e.created_at >= ? AND e.created_at < ?" + tail);
        List<Object> args = new ArrayList<>(List.of(start, end, start, end));
        if (filtered) {
            sql.append(" AND e.anon_id IN (SELECT ft.anon_id FROM ft WHERE TRUE");
            if (sourceF != null) {
                sql.append(" AND ").append(channel).append(" = ?");
                args.add(sourceF);
            }
            if (linkF != null) {
                sql.append(" AND ft.link_code = ?");
                args.add(linkF);
            }
            if (campaignF != null) {
                sql.append(" AND LOWER(ft.campaign) = ?");
                args.add(campaignF);
            }
            sql.append(")");
        }
        sql.append(") ev GROUP BY GROUPING SETS ((ev.event, ev.d), (ev.event))");
        Map<String, Long[]> totals = new HashMap<>();
        Map<String, Map<LocalDate, Long>> days = new HashMap<>();
        jdbc.query(sql.toString(), rs -> {
            String ev = rs.getString("event");
            if (rs.getInt("total") == 1) {
                totals.put(ev, new Long[] {rs.getLong("c"), rs.getLong("u")});
            } else {
                days.computeIfAbsent(ev, k -> new TreeMap<>()).put(rs.getDate("d").toLocalDate(), rs.getLong("u"));
            }
        }, args.toArray());
        Map<String, Counts> counts = new HashMap<>();
        totals.forEach((ev, t) -> counts.put(ev, new Counts(t[0], t[1], days.getOrDefault(ev, Map.of()))));

        // 2) what the server stored (only when no channel is chosen: an appointment has no anon_id to tie to one)
        Map<LocalDate, Long> confirmedDaily = new TreeMap<>();
        long[] confirmedTotal = {0};
        if (!filtered) {
            jdbc.query("SELECT " + day("a.created_at") + " AS d, COUNT(*) AS c FROM appointments a "
                    + "JOIN businesses b ON b.id = a.business_id WHERE NOT COALESCE(b.is_test, FALSE) "
                    + "AND a.booking_source IN " + CUSTOMER_SOURCES + " AND a.created_at >= ? AND a.created_at < ? GROUP BY 1",
                    rs -> {
                        confirmedDaily.put(rs.getDate("d").toLocalDate(), rs.getLong("c"));
                        confirmedTotal[0] += rs.getLong("c");
                    }, start, end);
        }

        List<Map<String, Object>> steps = new ArrayList<>();
        Long prev = null;
        List<String[]> all = new ArrayList<>(FunnelSteps.CUSTOMER_STEPS);
        all.addAll(FunnelSteps.CUSTOMER_SIDE_STEPS);
        if (!"web".equals(platformF)) all.add(new String[] {"login_done", "Giriş tamamlandı"});
        int mainCount = FunnelSteps.CUSTOMER_STEPS.size();
        for (int i = 0; i < all.size(); i++) {
            String key = all.get(i)[0];
            boolean main = i < mainCount;
            Counts c = counts.getOrDefault(key, new Counts(0, 0, Map.of()));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("key", key);
            row.put("label", all.get(i)[1]);
            row.put("main", main);
            row.put("count", c.count());
            row.put("unique", c.unique());
            Double conv = null;
            if (main) {
                if (prev != null && prev > 0) conv = Math.round(c.unique() * 1000.0 / prev) / 10.0;
                if (c.unique() > 0) prev = c.unique();
            }
            row.put("conversionPct", conv);
            row.put("dropOffPct", conv == null ? null : Math.max(0.0, Math.round((100.0 - conv) * 10) / 10.0));
            if ("booking_created".equals(key)) {
                row.put("serverConfirmed", !filtered ? confirmedTotal[0] : null);
                row.put("serverConfirmedLabel", CONFIRMED_LABEL);
            }
            steps.add(row);
        }

        List<Map<String, Object>> daily = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Map<String, Long> perStep = new LinkedHashMap<>();
            for (String[] s : all) {
                Counts c = counts.get(s[0]);
                perStep.put(s[0], c == null ? 0L : c.daily().getOrDefault(d, 0L));
            }
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", d.toString());
            day.put("steps", perStep);
            day.put("serverConfirmed", !filtered ? confirmedDaily.getOrDefault(d, 0L) : null);
            daily.add(day);
        }

        // 3) channels of the visitors in the range (first touch), most visitors first
        List<Map<String, Object>> sources = new ArrayList<>();
        jdbc.query("WITH " + AttributionSql.firstTouchCte(tail, appCond) + " SELECT " + channel + " AS ch, COUNT(*) AS n FROM ft GROUP BY 1 ORDER BY n DESC, ch",
                rs -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("source", rs.getString("ch"));
                    r.put("visitors", rs.getLong("n"));
                    sources.add(r);
                }, start, end);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("timezone", FunnelReportService.ZONE.getId());
        out.put("source", sourceF);
        out.put("link", linkF);
        out.put("campaign", campaignF);
        out.put("platform", platformF);
        out.put("includeTest", includeTest);
        out.put("steps", steps);
        out.put("daily", daily);
        out.put("sources", sources);
        return out;
    }

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(FunnelReportService.ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }
}

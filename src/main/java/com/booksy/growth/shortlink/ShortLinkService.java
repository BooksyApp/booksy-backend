package com.booksy.growth.shortlink;

import java.net.URI;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.platform.security.IpOrigin;

/**
 * Short links (https://getbooqi.tech/go/&lt;code&gt;) for flyers, QR codes and DMs. A link points only at a path on
 * the booqi site, never at another host, so it cannot be turned into an open redirect. A click stores the day, an
 * origin label and a device class; never the IP or the user agent itself.
 */
@Service
@Slf4j
public class ShortLinkService {

    static final ZoneId BAKU = ZoneId.of("Asia/Baku");
    static final String ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    static final Pattern CODE = Pattern.compile("^[a-z0-9]{6,8}$");
    private static final Pattern TAG = Pattern.compile("^[a-z0-9][a-z0-9_.\\-]{0,63}$");
    private static final Pattern PATH_OK = Pattern.compile("^/[A-Za-z0-9\\-._~!$&'()*+,;=:@%/?#\\[\\]]*$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final String siteUrl;

    public ShortLinkService(JdbcTemplate jdbc, @Value("${app.site-url:}") String siteUrl) {
        this.jdbc = jdbc;
        String s = siteUrl == null ? "" : siteUrl.trim().replaceAll("/+$", "");
        this.siteUrl = s.isEmpty() ? "https://getbooqi.tech" : s;
    }

    public String siteUrl() {
        return siteUrl;
    }

    public String shortUrl(String code) {
        return siteUrl + "/go/" + code;
    }

    // ---- target validation ----

    /**
     * A path on the booqi site ("/salon/x?src=qr"), from either a path or a getbooqi.tech URL.
     * Throws IllegalArgumentException (Azerbaijani message) for anything else.
     */
    public static String normalizeTarget(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) throw new IllegalArgumentException("Hədəf ünvan boşdur");
        if (t.length() > 500) throw new IllegalArgumentException("Hədəf ünvan çox uzundur");
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c <= ' ' || c == '\\' || c == 127) throw new IllegalArgumentException("Hədəf ünvanda yolverilməz simvol var");
        }
        if (!t.startsWith("/")) {
            URI u;
            try {
                u = URI.create(t);
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("Hədəf ünvan düz deyil");
            }
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            boolean ours = "https".equalsIgnoreCase(u.getScheme()) && u.getUserInfo() == null && u.getPort() == -1
                    && (host.equals("getbooqi.tech") || host.equals("www.getbooqi.tech"));
            if (!ours) throw new IllegalArgumentException("Yalnız getbooqi.tech ünvanına yönləndirmək olar");
            String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath();
            t = path + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
        }
        if (t.startsWith("//") || t.startsWith("/\\")) throw new IllegalArgumentException("Hədəf ünvan düz deyil");
        if (t.equals("/go") || t.startsWith("/go/")) throw new IllegalArgumentException("Qısa link başqa qısa linkə yönləndirilə bilməz");
        if (!PATH_OK.matcher(t).matches()) throw new IllegalArgumentException("Hədəf ünvanda yolverilməz simvol var");
        return t;
    }

    static String tag(String raw, String field) {
        if (raw == null || raw.isBlank()) return null;
        String v = raw.trim().toLowerCase(Locale.ROOT);
        if (!TAG.matcher(v).matches()) throw new IllegalArgumentException(field + " yalnız kiçik hərf, rəqəm, _ . - ola bilər");
        return v;
    }

    // ---- admin ----

    public record CreateRequest(String label, String targetPath, String utmSource, String utmMedium, String utmCampaign, String code) {}

    public Map<String, Object> create(CreateRequest in, String actor) {
        String label = in.label() == null ? "" : in.label().trim();
        if (label.isEmpty()) throw new IllegalArgumentException("Ad boşdur");
        if (label.length() > 120) throw new IllegalArgumentException("Ad çox uzundur");
        String target = normalizeTarget(in.targetPath());
        String us = tag(in.utmSource(), "utm_source");
        String um = tag(in.utmMedium(), "utm_medium");
        String uc = tag(in.utmCampaign(), "utm_campaign");
        String wanted = in.code() == null || in.code().isBlank() ? null : in.code().trim().toLowerCase(Locale.ROOT);
        if (wanted != null && !CODE.matcher(wanted).matches()) throw new IllegalArgumentException("Kod 6-8 kiçik hərf və ya rəqəmdən ibarət olmalıdır");
        for (int attempt = 0; attempt < 8; attempt++) {
            String code = wanted != null ? wanted : randomCode();
            try {
                jdbc.update("INSERT INTO short_links (code, label, target_path, utm_source, utm_medium, utm_campaign, created_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)", code, label, target, us, um, uc, actor);
                audit(actor, "short_link.created", code, target);
                return get(code);
            } catch (DuplicateKeyException e) {
                if (wanted != null) throw new IllegalArgumentException("Bu kod artıq var");
            }
        }
        throw new IllegalStateException("Kod yaradıla bilmədi, yenidən cəhd edin");
    }

    /** Each row also carries visitors / signups / bookings of the anonymous browsers that arrived with the code (all time, real traffic). */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> rows = jdbc.query(ROW_SQL + " ORDER BY l.created_at DESC, l.id DESC LIMIT 500", (rs, i) -> row(rs));
        Map<String, long[]> perCode = new java.util.HashMap<>();
        jdbc.query("SELECT link_code, COUNT(DISTINCT anon_id) AS v, COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_done') AS s, "
                + "COUNT(DISTINCT anon_id) FILTER (WHERE event = 'booking_created') AS b FROM funnel_events "
                + "WHERE app = 'web_customer' AND link_code IS NOT NULL "
                + "AND (origin IS NULL OR origin NOT IN ('GOOGLE', 'APPLE', 'TEST')) GROUP BY link_code",
                rs -> {
                    perCode.put(rs.getString("link_code"), new long[] {rs.getLong("v"), rs.getLong("s"), rs.getLong("b")});
                });
        for (Map<String, Object> r : rows) {
            long[] f = perCode.getOrDefault(String.valueOf(r.get("code")), new long[3]);
            r.put("visitors", f[0]);
            r.put("signups", f[1]);
            r.put("bookings", f[2]);
        }
        return rows;
    }

    public Map<String, Object> get(String code) {
        List<Map<String, Object>> rows = jdbc.query(ROW_SQL + " WHERE l.code = ?", (rs, i) -> row(rs), code);
        if (rows.isEmpty()) throw new java.util.NoSuchElementException("Qısa link tapılmadı");
        return rows.get(0);
    }

    public Map<String, Object> setActive(String code, boolean active, String actor) {
        int n = jdbc.update("UPDATE short_links SET active = ? WHERE code = ?", active, code);
        if (n == 0) throw new java.util.NoSuchElementException("Qısa link tapılmadı");
        audit(actor, active ? "short_link.activated" : "short_link.deactivated", code, null);
        return get(code);
    }

    private static final String ROW_SQL = "SELECT l.code, l.label, l.target_path, l.utm_source, l.utm_medium, l.utm_campaign, "
            + "l.created_by, l.created_at, l.active, (SELECT COUNT(*) FROM short_link_clicks c WHERE c.code = l.code) AS clicks "
            + "FROM short_links l";

    private Map<String, Object> row(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> r = new LinkedHashMap<>();
        String code = rs.getString("code");
        r.put("code", code);
        r.put("label", rs.getString("label"));
        r.put("url", shortUrl(code));
        r.put("targetPath", rs.getString("target_path"));
        r.put("utmSource", rs.getString("utm_source"));
        r.put("utmMedium", rs.getString("utm_medium"));
        r.put("utmCampaign", rs.getString("utm_campaign"));
        r.put("active", rs.getBoolean("active"));
        r.put("createdBy", rs.getString("created_by"));
        Timestamp at = rs.getTimestamp("created_at");
        r.put("createdAt", at == null ? null : at.toInstant().toString());
        r.put("clicks", rs.getLong("clicks"));
        return r;
    }

    /** {code, url, from, to, clicks, byDay[{date,clicks}], byDevice[{device,clicks}], signups, bookings, visitors}. */
    public Map<String, Object> stats(String code, LocalDate from, LocalDate to) {
        Map<String, Object> link = get(code);
        LocalDate today = LocalDate.now(BAKU);
        LocalDate end = to == null ? today : to;
        LocalDate begin = from == null ? end.minusDays(29) : from;
        if (begin.isAfter(end)) throw new IllegalArgumentException("from is after to");
        if (begin.plusDays(366).isBefore(end)) throw new IllegalArgumentException("range is longer than 366 days");
        Timestamp start = utc(begin);
        Timestamp stop = utc(end.plusDays(1));

        long[] total = {0};
        Map<LocalDate, Long> perDay = new java.util.TreeMap<>();
        jdbc.query("SELECT ((at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date AS d, COUNT(*) AS c FROM short_link_clicks "
                + "WHERE code = ? AND at >= ? AND at < ? GROUP BY 1", rs -> {
                    perDay.put(rs.getDate("d").toLocalDate(), rs.getLong("c"));
                    total[0] += rs.getLong("c");
                }, code, start, stop);
        List<Map<String, Object>> byDay = new ArrayList<>();
        for (LocalDate d = begin; !d.isAfter(end); d = d.plusDays(1)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", d.toString());
            m.put("clicks", perDay.getOrDefault(d, 0L));
            byDay.add(m);
        }
        List<Map<String, Object>> byDevice = new ArrayList<>();
        jdbc.query("SELECT COALESCE(device, 'other') AS device, COUNT(*) AS c FROM short_link_clicks "
                + "WHERE code = ? AND at >= ? AND at < ? GROUP BY 1 ORDER BY c DESC, 1", rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("device", rs.getString("device"));
                    m.put("clicks", rs.getLong("c"));
                    byDevice.add(m);
                }, code, start, stop);
        // People who arrived with this code: distinct anonymous browsers of the customer site, by what they then did.
        long[] funnel = new long[3];
        jdbc.query("SELECT COUNT(DISTINCT anon_id) AS v, COUNT(DISTINCT anon_id) FILTER (WHERE event = 'signup_done') AS s, "
                + "COUNT(DISTINCT anon_id) FILTER (WHERE event = 'booking_created') AS b FROM funnel_events "
                + "WHERE app = 'web_customer' AND link_code = ? AND created_at >= ? AND created_at < ? "
                + "AND (origin IS NULL OR origin NOT IN ('GOOGLE', 'APPLE', 'TEST'))", rs -> {
                    funnel[0] = rs.getLong("v");
                    funnel[1] = rs.getLong("s");
                    funnel[2] = rs.getLong("b");
                }, code, start, stop);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("url", shortUrl(code));
        out.put("from", begin.toString());
        out.put("to", end.toString());
        out.put("clicks", total[0]);
        out.put("byDay", byDay);
        out.put("byDevice", byDevice);
        out.put("visitors", funnel[0]);
        out.put("signups", funnel[1]);
        out.put("bookings", funnel[2]);
        return out;
    }

    // ---- public redirect ----

    /** Where /go/{code} sends the visitor, and records the click. Anything unknown goes to the home page. */
    public String resolveAndRecord(String code, String ip, String userAgent) {
        String home = siteUrl + "/";
        if (code == null || !CODE.matcher(code).matches()) return home;
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList("SELECT target_path, utm_source, utm_medium, utm_campaign FROM short_links WHERE code = ? AND active", code);
        } catch (RuntimeException e) {
            log.debug("short link lookup failed: {}", e.toString());
            return home;
        }
        if (rows.isEmpty()) return home;
        Map<String, Object> r = rows.get(0);
        try {
            jdbc.update("INSERT INTO short_link_clicks (code, origin, device) VALUES (?, ?, ?)", code, IpOrigin.label(ip), device(userAgent));
        } catch (RuntimeException e) {
            log.debug("short link click not stored: {}", e.toString());
        }
        return build(siteUrl, (String) r.get("target_path"), code, (String) r.get("utm_source"), (String) r.get("utm_medium"),
                (String) r.get("utm_campaign"));
    }

    /** target + utm_* (kept if the target already has them) + s=code, which the web remembers as the first touch. */
    static String build(String site, String target, String code, String us, String um, String uc) {
        String path = target;
        String frag = "";
        int h = path.indexOf('#');
        if (h >= 0) {
            frag = path.substring(h);
            path = path.substring(0, h);
        }
        StringBuilder sb = new StringBuilder(path);
        String q = path.contains("?") ? path.substring(path.indexOf('?') + 1) : "";
        char sep = path.contains("?") ? '&' : '?';
        String[][] add = {{"utm_source", us}, {"utm_medium", um}, {"utm_campaign", uc}, {"s", code}};
        for (String[] kv : add) {
            if (kv[1] == null || kv[1].isEmpty()) continue;
            if (hasParam(q, kv[0])) continue;
            sb.append(sep).append(kv[0]).append('=').append(java.net.URLEncoder.encode(kv[1], java.nio.charset.StandardCharsets.UTF_8));
            sep = '&';
        }
        return site + sb + frag;
    }

    private static boolean hasParam(String query, String name) {
        for (String p : query.split("&")) {
            if (p.equals(name) || p.startsWith(name + "=")) return true;
        }
        return false;
    }

    /** ios | android | desktop | other, from the user agent. The agent itself is never stored. */
    static String device(String ua) {
        if (ua == null || ua.isBlank()) return "other";
        String u = ua.toLowerCase(Locale.ROOT);
        if (u.contains("iphone") || u.contains("ipad") || u.contains("ipod")) return "ios";
        if (u.contains("android")) return "android";
        if (u.contains("windows nt") || u.contains("macintosh") || u.contains("x11") || u.contains("cros")) return "desktop";
        return "other";
    }

    private static String randomCode() {
        StringBuilder sb = new StringBuilder(7);
        for (int i = 0; i < 7; i++) sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        return sb.toString();
    }

    private static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(BAKU).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }

    private void audit(String actor, String action, String code, String detail) {
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) VALUES (?, ?, 'short_link', ?, ?)",
                    actor == null ? "unknown" : actor, action, code, detail);
        } catch (RuntimeException e) {
            log.warn("Could not write audit row for {}: {}", action, e.toString());
        }
    }
}

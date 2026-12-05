package com.booksy.platform.ops;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * "Sistemin nəbzi": six quiet component probes for the Nəzarət page. Cheap by design: the database probe is
 * SELECT 1, site/admin reuse ReleasesService (its own 5 min cache), mail looks at the last 20 notification_log
 * rows, alerts only asks whether a channel is configured. The whole answer is cached for 30 s. No secrets.
 */
@Service
public class ControlPulseService {

    private static final Logger log = LoggerFactory.getLogger(ControlPulseService.class);
    static final long TTL_MS = 30_000;

    private final JdbcTemplate jdbc;
    private final ReleasesService releases;
    private final AlertChannels channels;

    private volatile Map<String, Object> cached;
    private volatile long cachedAt;

    public ControlPulseService(JdbcTemplate jdbc, ReleasesService releases, AlertChannels channels) {
        this.jdbc = jdbc;
        this.releases = releases;
        this.channels = channels;
    }

    public Map<String, Object> pulse() {
        Map<String, Object> c = cached;
        if (c != null && System.currentTimeMillis() - cachedAt < TTL_MS) return c;
        synchronized (this) {
            c = cached;
            if (c != null && System.currentTimeMillis() - cachedAt < TTL_MS) return c;
            c = compute();
            cached = c;
            cachedAt = System.currentTimeMillis();
            return c;
        }
    }

    /** Mail is fine unless more than half of the last rows failed. Pure, unit-tested. */
    static boolean mailOk(int total, int failed) {
        return total == 0 || failed * 2 <= total;
    }

    private static Map<String, Object> comp(String key, String label, boolean ok, String checkedAt, String note) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("label", label);
        m.put("ok", ok);
        m.put("checkedAt", checkedAt);
        if (note != null) m.put("note", note);
        return m;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> compute() {
        String now = Instant.now().toString();
        List<Map<String, Object>> comps = new ArrayList<>();
        comps.add(comp("backend", "Server", true, now, null));

        // database
        long t0 = System.nanoTime();
        boolean dbOk;
        String dbNote;
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            dbOk = true;
            dbNote = (System.nanoTime() - t0) / 1_000_000 + " ms";
        } catch (RuntimeException e) {
            dbOk = false;
            dbNote = "Bazaya qoşulmaq olmadı";
            log.warn("pulse: database probe failed: {}", e.toString());
        }
        String dbAt = Instant.now().toString();

        // site + admin (fixed link list, own cache)
        List<Map<String, Object>> links = List.of();
        Map<String, Object> backend = Map.of();
        try {
            Map<String, Object> snap = releases.snapshot();
            links = (List<Map<String, Object>>) snap.getOrDefault("links", List.of());
            backend = (Map<String, Object>) snap.getOrDefault("backend", Map.of());
        } catch (RuntimeException e) {
            log.warn("pulse: releases snapshot failed: {}", e.toString());
        }
        int down = 0;
        for (Map<String, Object> l : links) if ("FAIL".equals(l.get("status"))) down++;
        comps.add(linkComp("site", "Sayt", links, "web"));
        comps.add(linkComp("admin", "Admin", links, "admin"));
        comps.add(comp("database", "Baza", dbOk, dbAt, dbNote));

        // mail: last 20 notification_log rows
        boolean mailOk = true;
        String mailNote = null;
        try {
            int[] tf = {0, 0};
            jdbc.query("SELECT status FROM notification_log ORDER BY id DESC LIMIT 20", rs -> {
                tf[0]++;
                if ("FAILED".equals(rs.getString("status"))) tf[1]++;
            });
            mailOk = mailOk(tf[0], tf[1]);
            mailNote = tf[0] == 0 ? "Hələ göndəriş yoxdur" : "Son " + tf[0] + " bildirişdən " + tf[1] + " çatmadı";
        } catch (RuntimeException e) {
            mailNote = "Yoxlanmadı";
            log.warn("pulse: mail probe failed: {}", e.toString());
        }
        comps.add(comp("mail", "E-poçt", mailOk, Instant.now().toString(), mailNote));

        // alerts: configured channels
        boolean email = false;
        boolean telegram = false;
        try {
            email = !channels.setting(AlertChannels.EMAIL_KEY).isEmpty();
            telegram = channels.telegramConfigured();
        } catch (RuntimeException e) {
            log.warn("pulse: alert settings unreadable: {}", e.toString());
        }
        comps.add(comp("alerts", "Xəbərdarlıq", email || telegram, Instant.now().toString(),
                email || telegram ? null : "Heç bir xəbərdarlıq kanalı qurulmayıb"));

        Map<String, Object> alerts = new LinkedHashMap<>();
        alerts.put("email", email);
        alerts.put("telegram", telegram);
        Map<String, Object> linkInfo = new LinkedHashMap<>();
        linkInfo.put("down", down);
        Map<String, Object> deploys = new LinkedHashMap<>();
        deploys.put("backend", backend.get("version"));
        if (backend.get("gitSha") != null) deploys.put("gitSha", backend.get("gitSha"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("components", comps);
        out.put("alerts", alerts);
        out.put("links", linkInfo);
        out.put("deploys", deploys);
        out.put("generatedAt", Instant.now().toString());
        return out;
    }

    private static Map<String, Object> linkComp(String key, String label, List<Map<String, Object>> links, String linkKey) {
        for (Map<String, Object> l : links) {
            if (linkKey.equals(l.get("key"))) {
                boolean ok = "OK".equals(l.get("status"));
                return comp(key, label, ok, String.valueOf(l.get("checkedAt")),
                        ok ? l.get("ms") + " ms" : "Cavab vermir (HTTP " + l.get("httpStatus") + ")");
            }
        }
        return comp(key, label, true, Instant.now().toString(), "Yoxlama hələ alınmayıb");
    }
}

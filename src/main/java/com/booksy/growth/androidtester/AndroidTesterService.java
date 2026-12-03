package com.booksy.growth.androidtester;

import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * Android closed test: people ask to be let in. Two modes, decided by platform settings:
 * AUTO ({@code app.android_optin_url} set): the opt-in link is mailed at once and the request is stored ADDED.
 * QUEUE (empty): stored PENDING until an admin adds the email in Play Console and marks it added, which mails
 * {@code app.android_url}. The public side never says whether an email is known.
 */
@Service
public class AndroidTesterService implements com.booksy.growth.api.AndroidTesterApi {

    private static final Logger log = LoggerFactory.getLogger(AndroidTesterService.class);

    static final int PER_MINUTE = 10;
    static final String OPTIN_KEY = "app.android_optin_url";
    static final String STORE_KEY = "app.android_url";
    static final String CUSTOMER_OPTIN_KEY = "app.customer_android_optin_url";
    static final String CUSTOMER_STORE_KEY = "app.customer_android_url";
    static final String BUSINESS = "BUSINESS";
    static final String CUSTOMER = "CUSTOMER";
    private static final Set<String> SOURCES = Set.of("STAFF_INVITE", "OWNER", "OTHER");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private static final String SELECT_ONE = "SELECT id, status, name, "
            + "(last_sent_at IS NULL OR last_sent_at < NOW() - INTERVAL '10 minutes') AS due "
            + "FROM android_tester_requests WHERE lower(email) = ? AND app = ?";

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;
    private final Cache<String, AtomicInteger> perIp = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterWrite(Duration.ofMinutes(1))
            .build();

    public AndroidTesterService(JdbcTemplate jdbc, PlatformMessageApi messages) {
        this.jdbc = jdbc;
        this.messages = messages;
    }

    /** {@code app}: BUSINESS (default) or CUSTOMER; anything else counts as BUSINESS. */
    public record RequestIn(String email, String name, String source, String app) {}

    static String appOf(String raw) {
        return raw != null && raw.trim().equalsIgnoreCase(CUSTOMER) ? CUSTOMER : BUSINESS;
    }

    /** Opt-in link: each app has its own (empty = queue mode). */
    String optinFor(String app) {
        // The customer app never falls back to the Business opt-in link (different app).
        if (CUSTOMER.equals(app)) return setting(CUSTOMER_OPTIN_KEY);
        return setting(OPTIN_KEY);
    }

    String storeFor(String app) {
        return setting(CUSTOMER.equals(app) ? CUSTOMER_STORE_KEY : STORE_KEY);
    }

    // ---- public side -------------------------------------------------------------------------------------

    /** Never throws and never reveals anything; returns whether a request was processed (for tests). */
    public boolean request(RequestIn in, String ip) {
        try {
            if (in == null || !allow(ip)) return false;
            String email = in.email() == null ? "" : in.email().trim().toLowerCase(Locale.ROOT);
            if (email.length() > 320 || !EMAIL.matcher(email).matches()) return false;
            String name = clip(in.name(), 200);
            String source = in.source() == null ? "OTHER" : in.source().trim().toUpperCase(Locale.ROOT);
            if (!SOURCES.contains(source)) source = "OTHER";
            String app = appOf(in.app());
            String optin = optinFor(app);
            boolean auto = !optin.isEmpty();

            List<Map<String, Object>> rows = jdbc.queryForList(SELECT_ONE, email, app);
            if (rows.isEmpty()) {
                try {
                    if (auto) {
                        jdbc.update("INSERT INTO android_tester_requests (email, name, source, app, status, added_at, last_sent_at) "
                                + "VALUES (?, ?, ?, ?, 'ADDED', NOW(), NOW())", email, name, source, app);
                    } else {
                        jdbc.update("INSERT INTO android_tester_requests (email, name, source, app, status) "
                                + "VALUES (?, ?, ?, ?, 'PENDING')", email, name, source, app);
                    }
                } catch (DuplicateKeyException race) {
                    return true; // a parallel request won; it sends the mail
                }
                if (auto) messages.sendAndroidTesterReady(email, name, optin);
                return true;
            }
            Map<String, Object> row = rows.get(0);
            long id = ((Number) row.get("id")).longValue();
            boolean added = "ADDED".equals(row.get("status"));
            boolean due = Boolean.TRUE.equals(row.get("due"));
            if (added && due) {
                String link = auto ? optin : storeFor(app);
                if (!link.isEmpty()) {
                    jdbc.update("UPDATE android_tester_requests SET last_sent_at = NOW() WHERE id = ?", id);
                    messages.sendAndroidTesterReady(email, name != null ? name : (String) row.get("name"), link);
                }
            } else if (!added && auto) {
                // Waited in the queue before an opt-in link existed: now there is one.
                jdbc.update("UPDATE android_tester_requests SET status = 'ADDED', added_at = NOW(), last_sent_at = NOW() "
                        + "WHERE id = ?", id);
                messages.sendAndroidTesterReady(email, name != null ? name : (String) row.get("name"), optin);
            }
            return true;
        } catch (Exception e) {
            log.warn("android tester request failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Invite emails call this so the recipient is on the tester list before they open the Play link. Only in queue
     * mode (no opt-in link for the app); stores PENDING, never mails, never throws, never touches an existing row.
     */
    @Override
    public void queueQuietly(String email, String name, String app, String source) {
        try {
            String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
            if (e.length() > 320 || !EMAIL.matcher(e).matches()) return;
            String ap = appOf(app);
            if (!optinFor(ap).isEmpty()) return;
            String src = source == null ? "OTHER" : source.trim().toUpperCase(Locale.ROOT);
            if (!SOURCES.contains(src)) src = "OTHER";
            jdbc.update("INSERT INTO android_tester_requests (email, name, source, app, status) "
                    + "VALUES (?, ?, ?, ?, 'PENDING') ON CONFLICT DO NOTHING", e, clip(name, 200), src, ap);
        } catch (Exception ex) {
            log.warn("android tester auto-queue failed: {}", ex.getClass().getSimpleName());
        }
    }

    boolean allow(String ip) {
        String key = ip == null || ip.isBlank() ? "unknown" : ip;
        return perIp.get(key, k -> new AtomicInteger()).incrementAndGet() <= PER_MINUTE;
    }

    // ---- admin side --------------------------------------------------------------------------------------

    public Map<String, Object> list(String status, String app) {
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (st != null && !st.equals("PENDING") && !st.equals("ADDED")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status: PENDING or ADDED");
        }
        String ap = app == null || app.isBlank() ? null : app.trim().toUpperCase(Locale.ROOT);
        if (ap != null && !ap.equals(BUSINESS) && !ap.equals(CUSTOMER)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "app: BUSINESS or CUSTOMER");
        }
        List<String> where = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (st != null) { where.add("status = ?"); args.add(st); }
        if (ap != null) { where.add("app = ?"); args.add(ap); }
        String sql = "SELECT id, email, name, source, app, status, created_at, added_at FROM android_tester_requests"
                + (where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where)) + " ORDER BY created_at DESC LIMIT 1000";
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args.toArray());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("id", r.get("id"));
            o.put("email", r.get("email"));
            o.put("name", r.get("name"));
            o.put("source", r.get("source"));
            o.put("app", r.get("app"));
            o.put("status", r.get("status"));
            o.put("createdAt", iso(r.get("created_at")));
            o.put("addedAt", iso(r.get("added_at")));
            items.add(o);
        }
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("PENDING", 0L);
        counts.put("ADDED", 0L);
        for (Map<String, Object> c : ap == null
                ? jdbc.queryForList("SELECT status, COUNT(*) AS n FROM android_tester_requests GROUP BY status")
                : jdbc.queryForList("SELECT status, COUNT(*) AS n FROM android_tester_requests WHERE app = ? GROUP BY status", ap)) {
            counts.put(String.valueOf(c.get("status")), ((Number) c.get("n")).longValue());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("counts", counts);
        return out;
    }

    /** Admin added the email in Play Console: mark ADDED and send the install email. */
    public void markAdded(long id) {
        Map<String, Object> row = require(id);
        String link = installLink(appOf((String) row.get("app")));
        jdbc.update("UPDATE android_tester_requests SET status = 'ADDED', added_at = COALESCE(added_at, NOW()), "
                + "last_sent_at = NOW() WHERE id = ?", id);
        messages.sendAndroidTesterReady((String) row.get("email"), (String) row.get("name"), link);
    }

    public void resend(long id) {
        Map<String, Object> row = require(id);
        if (!"ADDED".equals(row.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Əvvəlcə əlavə edilmiş kimi işarələyin");
        }
        String link = installLink(appOf((String) row.get("app")));
        jdbc.update("UPDATE android_tester_requests SET last_sent_at = NOW() WHERE id = ?", id);
        messages.sendAndroidTesterReady((String) row.get("email"), (String) row.get("name"), link);
    }

    public void delete(long id) {
        if (jdbc.update("DELETE FROM android_tester_requests WHERE id = ?", id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Tapılmadı");
        }
    }

    // ---- helpers -----------------------------------------------------------------------------------------

    private Map<String, Object> require(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, email, name, status, app FROM android_tester_requests WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Tapılmadı");
        return rows.get(0);
    }

    /** The opt-in link when there is one, else the Play Store link; both empty is the admin's to fix. */
    private String installLink(String app) {
        String optin = optinFor(app);
        if (!optin.isEmpty()) return optin;
        String store = storeFor(app);
        if (store.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    (CUSTOMER.equals(app) ? CUSTOMER_STORE_KEY : STORE_KEY) + " boşdur");
        }
        return store;
    }

    String setting(String key) {
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
            return v.isEmpty() || v.get(0) == null ? "" : v.get(0).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static String clip(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static String iso(Object ts) {
        if (ts instanceof Timestamp t) return t.toInstant().toString();
        return ts == null ? null : ts.toString();
    }
}

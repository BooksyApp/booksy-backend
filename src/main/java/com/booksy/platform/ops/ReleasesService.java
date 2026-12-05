package com.booksy.platform.ops;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;

/**
 * Back-office "releases and link health". Only a FIXED list of URLs is ever fetched (no caller input,
 * so no SSRF). Results are cached for 5 minutes, checks run in parallel under a hard deadline, and
 * nothing here throws.
 */
@Service
@Slf4j
public class ReleasesService {

    static final Duration TTL = Duration.ofMinutes(5);
    static final Duration PER_REQUEST = Duration.ofSeconds(2);
    static final long HARD_DEADLINE_MS = 6000;

    private record App(String app, String storeId, String bundle) {}

    private record Link(String key, String label, String url, boolean followRedirects, Set<Integer> okCodes,
                        boolean expectedMissing) {}

    private static final List<App> APPS = List.of(
            new App("business", "6839543763", "az.booqi.business"),
            new App("customer", "6839346525", "az.booqi.app"));

    private static final Set<Integer> ANY_2XX = Set.of(200, 201, 202, 203, 204, 206);

    private static final List<Link> LINKS = List.of(
            new Link("appstore_business", "App Store (Business)",
                    "https://apps.apple.com/az/app/booqi-business-salon-booking/id6839543763", true, ANY_2XX, false),
            new Link("web", "getbooqi.tech", "https://getbooqi.tech/", true, ANY_2XX, false),
            new Link("sitemap", "sitemap.xml", "https://getbooqi.tech/sitemap.xml", true, ANY_2XX, false),
            new Link("robots", "robots.txt", "https://getbooqi.tech/robots.txt", true, ANY_2XX, false),
            new Link("admin", "Admin panel", "https://admin.getbooqi.tech/super-cloundo/", false,
                    Set.of(200, 301, 302, 401), false),
            new Link("play_business", "Google Play (Business)",
                    "https://play.google.com/store/apps/details?id=az.booqi.business", true, ANY_2XX, true));

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient follow = HttpClient.newBuilder().connectTimeout(PER_REQUEST)
            .followRedirects(HttpClient.Redirect.NORMAL).build();
    private final HttpClient noFollow = HttpClient.newBuilder().connectTimeout(PER_REQUEST)
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ExecutorService pool = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "releases-check");
        t.setDaemon(true);
        return t;
    });

    private BuildProperties build;
    private volatile Map<String, Object> cached;
    private volatile long cachedAt;
    /** Previous result per link (in memory) for the "FAIL only after 2 consecutive failures" rule. */
    private final Map<String, LinkHealthRule.State> linkState = new ConcurrentHashMap<>();

    @Autowired(required = false)
    void setBuild(BuildProperties build) {
        this.build = build;
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> c = cached;
        if (c != null && System.currentTimeMillis() - cachedAt < TTL.toMillis()) return c;
        synchronized (this) {
            c = cached;
            if (c != null && System.currentTimeMillis() - cachedAt < TTL.toMillis()) return c;
            try {
                c = compute();
                cached = c;
                cachedAt = System.currentTimeMillis();
            } catch (RuntimeException e) {
                log.warn("releases snapshot failed: {}", e.toString());
                if (c == null) c = fallback();
            }
            return c;
        }
    }

    private Map<String, Object> compute() {
        List<CompletableFuture<Map<String, Object>>> ios = new ArrayList<>();
        for (App a : APPS) ios.add(CompletableFuture.supplyAsync(() -> lookup(a), pool));
        List<CompletableFuture<Map<String, Object>>> links = new ArrayList<>();
        for (Link l : LINKS) links.add(CompletableFuture.supplyAsync(() -> check(l), pool));

        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HARD_DEADLINE_MS);
        List<Map<String, Object>> iosOut = new ArrayList<>();
        for (int i = 0; i < ios.size(); i++) {
            App a = APPS.get(i);
            iosOut.add(await(ios.get(i), deadline, () -> timedOutApp(a)));
        }
        List<Map<String, Object>> linksOut = new ArrayList<>();
        for (int i = 0; i < links.size(); i++) {
            Link l = LINKS.get(i);
            linksOut.add(await(links.get(i), deadline, () -> check(l, null, HARD_DEADLINE_MS)));
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("backend", backend());
        out.put("stores", Map.of("ios", iosOut));
        out.put("links", linksOut);
        out.put("notes", List.of(
                "Play versiyası: bilinmir",
                "Veb versiyası: bilinmir",
                "Admin versiyası: bilinmir",
                "Hub versiyası: bilinmir",
                "Google Play siyahısı hələ ictimai deyil (NOT_PUBLIC) - xəta deyil"));
        return out;
    }

    private <T> T await(CompletableFuture<T> f, long deadlineNanos, java.util.function.Supplier<T> onFail) {
        try {
            long left = Math.max(1, deadlineNanos - System.nanoTime());
            return f.get(left, TimeUnit.NANOSECONDS);
        } catch (Exception e) {
            f.cancel(true);
            return onFail.get();
        }
    }

    private Map<String, Object> backend() {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("version", build == null ? null : build.getVersion());
        String sha = firstEnv("GIT_SHA", "GIT_COMMIT", "SOURCE_COMMIT", "COMMIT_SHA");
        b.put("gitSha", sha);
        b.put("builtAt", build == null || build.getTime() == null ? null : build.getTime().toString());
        return b;
    }

    private static String firstEnv(String... names) {
        for (String n : names) {
            String v = System.getenv(n);
            if (v != null && !v.isBlank()) return v.trim();
        }
        return null;
    }

    private Map<String, Object> lookup(App a) {
        String checked = Instant.now().toString();
        try {
            HttpRequest req = HttpRequest.newBuilder(
                            URI.create("https://itunes.apple.com/lookup?id=" + a.storeId() + "&country=az"))
                    .timeout(PER_REQUEST).GET().build();
            HttpResponse<String> res = follow.send(req, HttpResponse.BodyHandlers.ofString());
            JsonNode results = mapper.readTree(res.body()).path("results");
            if (res.statusCode() / 100 == 2 && results.isArray() && results.size() > 0) {
                JsonNode r = results.get(0);
                Map<String, Object> m = app(a, checked);
                m.put("name", text(r, "trackName"));
                m.put("version", text(r, "version"));
                m.put("releaseDate", text(r, "currentVersionReleaseDate"));
                m.put("minOs", text(r, "minimumOsVersion"));
                m.put("inAppStore", true);
                return m;
            }
            Map<String, Object> m = app(a, checked);
            m.put("inAppStore", false);
            return m;
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return timedOutApp(a);
        }
    }

    private Map<String, Object> timedOutApp(App a) {
        Map<String, Object> m = app(a, Instant.now().toString());
        m.put("inAppStore", false);
        m.put("error", "lookup failed");
        return m;
    }

    private Map<String, Object> app(App a, String checkedAt) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("app", a.app());
        m.put("storeId", a.storeId());
        m.put("name", null);
        m.put("version", null);
        m.put("releaseDate", null);
        m.put("minOs", null);
        m.put("inAppStore", false);
        m.put("checkedAt", checkedAt);
        return m;
    }

    private static String text(JsonNode n, String f) {
        JsonNode v = n.path(f);
        return v.isMissingNode() || v.isNull() ? null : v.asText();
    }

    private Map<String, Object> check(Link l) {
        long t0 = System.nanoTime();
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(l.url())).timeout(PER_REQUEST)
                    .header("User-Agent", "booqi-linkcheck/1.0").GET().build();
            HttpResponse<Void> res = (l.followRedirects() ? follow : noFollow)
                    .send(req, HttpResponse.BodyHandlers.discarding());
            return check(l, res.statusCode(), (System.nanoTime() - t0) / 1_000_000);
        } catch (Exception e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return check(l, null, (System.nanoTime() - t0) / 1_000_000);
        }
    }

    /** http == null: timeout / connection error. */
    private Map<String, Object> check(Link l, Integer http, long ms) {
        String raw = LinkHealthRule.classify(http, l.okCodes(), l.expectedMissing());
        if (http == null && l.expectedMissing()) raw = LinkHealthRule.NOT_PUBLIC;
        LinkHealthRule.Outcome o = LinkHealthRule.apply(linkState.get(l.key()), raw, http);
        linkState.put(l.key(), o.next());
        Map<String, Object> m = linkResult(l, o.displayStatus(), http, ms);
        if (o.note() != null) m.put("note", o.note());
        return m;
    }

    private Map<String, Object> linkResult(Link l, String status, Integer http, long ms) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", l.key());
        m.put("label", l.label());
        m.put("url", l.url());
        m.put("status", status);
        m.put("httpStatus", http);
        m.put("ms", ms);
        m.put("checkedAt", Instant.now().toString());
        if ("NOT_PUBLIC".equals(status)) m.put("note", "Hələ ictimai deyil - xəta sayılmır");
        return m;
    }

    private Map<String, Object> fallback() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("backend", backend());
        out.put("stores", Map.of("ios", List.of()));
        out.put("links", List.of());
        out.put("notes", List.of("Yoxlama alınmadı"));
        return out;
    }
}

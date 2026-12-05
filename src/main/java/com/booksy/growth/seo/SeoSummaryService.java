package com.booksy.growth.seo;

import java.io.IOException;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.business.api.ListedSalons;

/**
 * Is the public site findable? Reads the live sitemap and a few salon pages from the one fixed site URL (never a
 * URL a caller supplies, so there is nothing to point at an internal host) and compares the sitemap with the
 * salons the public API lists. Cached for 10 minutes; a failure is reported as an issue, never thrown.
 */
@Service
@Slf4j
public class SeoSummaryService {

    static final Duration TTL = Duration.ofMinutes(10);
    static final int MAX_BYTES = 2_000_000;
    static final int SAMPLES = 5;

    private static final Pattern LOC = Pattern.compile("<loc>\\s*([^<\\s]+)\\s*</loc>", Pattern.CASE_INSENSITIVE);
    private static final Pattern TITLE = Pattern.compile("<title[^>]*>([^<]*)</title>", Pattern.CASE_INSENSITIVE);
    private static final Pattern CANONICAL = Pattern.compile("<link\\b[^>]*rel=[\"']canonical[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern DESCRIPTION = Pattern.compile("<meta\\b[^>]*name=[\"']description[\"'][^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern LD = Pattern.compile("<script\\b[^>]*application/ld\\+json[^>]*>(.*?)</script>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern LD_BUSINESS = Pattern.compile("\"@type\"\\s*:\\s*\"(LocalBusiness|HairSalon|NailSalon|DaySpa|BeautySalon|HealthAndBeautyBusiness|BarberShop)\"");

    private final JdbcTemplate jdbc;
    private final String site;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    private volatile Map<String, Object> cached;
    private volatile Instant cachedAt = Instant.EPOCH;

    public SeoSummaryService(JdbcTemplate jdbc, @Value("${growth.seo.site-url:https://getbooqi.tech}") String site) {
        this.jdbc = jdbc;
        this.site = site == null || site.isBlank() ? "https://getbooqi.tech" : site.trim().replaceAll("/+$", "");
    }

    public Map<String, Object> summary() {
        Map<String, Object> c = cached;
        if (c != null && Instant.now().isBefore(cachedAt.plus(TTL))) return c;
        synchronized (this) {
            if (cached != null && Instant.now().isBefore(cachedAt.plus(TTL))) return cached;
            Map<String, Object> fresh;
            try {
                fresh = build();
            } catch (RuntimeException e) {
                log.warn("SEO summary failed: {}", e.toString());
                fresh = failure();
            }
            cached = fresh;
            cachedAt = Instant.now();
            return fresh;
        }
    }

    private Map<String, Object> build() {
        List<String> issues = new ArrayList<>();
        String now = Instant.now().toString();

        String xml = fetch(site + "/sitemap.xml");
        List<String> locs = new ArrayList<>();
        if (xml != null) {
            Matcher m = LOC.matcher(xml);
            while (m.find()) locs.add(m.group(1));
        }
        List<String> salonUrls = new ArrayList<>();
        int categories = 0;
        int other = 0;
        for (String u : locs) {
            String path = pathOf(u);
            if (path.startsWith("/salon/")) salonUrls.add(u);
            else if (path.equals("/categories") || path.startsWith("/categories/") || path.startsWith("/category/")) categories++;
            else other++;
        }
        Map<String, Object> sitemap = new LinkedHashMap<>();
        sitemap.put("total", locs.size());
        sitemap.put("salons", salonUrls.size());
        sitemap.put("categories", categories);
        sitemap.put("other", other);
        sitemap.put("checkedAt", now);

        boolean robotsOk = false;
        String robots = fetch(site + "/robots.txt");
        if (robots != null) robotsOk = robots.toLowerCase().contains("user-agent");
        Map<String, Object> robotsOut = new LinkedHashMap<>();
        robotsOut.put("ok", robotsOk);

        int publicSalons = -1;
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM businesses b WHERE " + ListedSalons.PREDICATE, Integer.class);
            publicSalons = n == null ? 0 : n;
        } catch (RuntimeException e) {
            log.warn("SEO summary: salon count failed: {}", e.toString());
        }

        List<Map<String, Object>> samples = sample(salonUrls);

        if (xml == null) issues.add("Sitemap açılmadı: " + site + "/sitemap.xml cavab vermir");
        else if (locs.isEmpty()) issues.add("Sitemap boşdur: heç bir ünvan tapılmadı");
        if (!robotsOk) issues.add("robots.txt açılmır və ya düz deyil");
        if (xml != null && publicSalons >= 0) {
            if (salonUrls.isEmpty() && publicSalons > 0) {
                issues.add("Sitemap-də salon yoxdur: " + publicSalons + " salon var, amma sitemap-də görünmür");
            } else if (publicSalons == 0 && !salonUrls.isEmpty()) {
                issues.add("Sitemap-də salon yoxdur: sitemap-də " + salonUrls.size() + " salon var, amma API siyahısı boşdur");
            } else if (publicSalons == 0) {
                issues.add("Açıq salon yoxdur: axtarış sistemlərinin göstərəcəyi bir şey yoxdur");
            } else if (salonUrls.size() < publicSalons) {
                issues.add("Sitemap-də " + salonUrls.size() + " salon var, API siyahısında " + publicSalons + " (keş 15 dəqiqə ola bilər)");
            }
        }
        for (Map<String, Object> s : samples) {
            if (Boolean.TRUE.equals(s.get("ok"))) continue;
            List<String> bad = new ArrayList<>();
            if (s.get("title") == null) bad.add("başlıq");
            if (s.get("canonical") == null) bad.add("canonical");
            if (!Boolean.TRUE.equals(s.get("hasDescription"))) bad.add("təsvir (description)");
            if (!Boolean.TRUE.equals(s.get("hasJsonLd"))) bad.add("strukturlaşmış data (LocalBusiness)");
            issues.add("Salon səhifəsində çatışmayan: " + (bad.isEmpty() ? "səhifə açılmadı" : String.join(", ", bad)) + " — " + s.get("url"));
        }

        List<String> notes = List.of("Google Search Console məlumatı yoxdur: API açarı lazımdır");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sitemap", sitemap);
        out.put("sitemapUrls", locs.size());
        out.put("robots", robotsOut);
        out.put("samples", samples);
        out.put("publicSalons", publicSalons);
        out.put("issues", issues);
        out.put("notes", notes);
        return out;
    }

    private Map<String, Object> failure() {
        Map<String, Object> sitemap = new LinkedHashMap<>();
        sitemap.put("total", 0);
        sitemap.put("salons", 0);
        sitemap.put("categories", 0);
        sitemap.put("other", 0);
        sitemap.put("checkedAt", Instant.now().toString());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sitemap", sitemap);
        out.put("sitemapUrls", 0);
        out.put("robots", Map.of("ok", false));
        out.put("samples", List.of());
        out.put("publicSalons", -1);
        out.put("issues", List.of("SEO yoxlaması alınmadı, bir az sonra yenidən cəhd edin"));
        out.put("notes", List.of("Google Search Console məlumatı yoxdur: API açarı lazımdır"));
        return out;
    }

    /** Up to SAMPLES salon pages spread over the list, checked in parallel (2 s each). */
    private List<Map<String, Object>> sample(List<String> salonUrls) {
        List<String> pick = new ArrayList<>();
        int n = salonUrls.size();
        for (int i = 0; i < Math.min(SAMPLES, n); i++) pick.add(salonUrls.get(n <= SAMPLES ? i : i * n / SAMPLES));
        List<CompletableFuture<Map<String, Object>>> fs = new ArrayList<>();
        for (String u : pick) fs.add(CompletableFuture.supplyAsync(() -> check(u)));
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < fs.size(); i++) {
            try {
                out.add(fs.get(i).get(5, TimeUnit.SECONDS));
            } catch (Exception e) {
                out.add(row(pick.get(i), null, null, false, false));
            }
        }
        return out;
    }

    private Map<String, Object> check(String url) {
        // Only pages of our own site: a sitemap entry that points elsewhere is not fetched.
        if (!sameSite(url)) return row(url, null, null, false, false);
        String html = fetch(url);
        if (html == null) return row(url, null, null, false, false);
        Matcher t = TITLE.matcher(html);
        String title = t.find() && !t.group(1).isBlank() ? t.group(1).trim() : null;
        String canonical = null;
        Matcher c = CANONICAL.matcher(html);
        if (c.find()) canonical = attr(c.group(), "href");
        boolean desc = false;
        Matcher d = DESCRIPTION.matcher(html);
        if (d.find()) desc = attr(d.group(), "content") != null;
        boolean ld = false;
        Matcher l = LD.matcher(html);
        while (l.find()) {
            if (LD_BUSINESS.matcher(l.group(1)).find()) ld = true;
        }
        return row(url, title, canonical, ld, desc);
    }

    private static Map<String, Object> row(String url, String title, String canonical, boolean ld, boolean desc) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("url", url);
        r.put("title", title);
        r.put("canonical", canonical);
        r.put("hasDescription", desc);
        r.put("hasJsonLd", ld);
        r.put("ok", title != null && canonical != null && desc && ld);
        return r;
    }

    private static String attr(String tag, String name) {
        Matcher m = Pattern.compile(name + "=[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE).matcher(tag);
        return m.find() && !m.group(1).isBlank() ? m.group(1) : null;
    }

    private boolean sameSite(String url) {
        try {
            URI u = URI.create(url);
            URI s = URI.create(site);
            return s.getScheme().equalsIgnoreCase(u.getScheme()) && s.getHost().equalsIgnoreCase(u.getHost()) && u.getPort() == s.getPort();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String pathOf(String url) {
        try {
            String p = URI.create(url).getPath();
            return p == null || p.isEmpty() ? "/" : p;
        } catch (RuntimeException e) {
            return "/";
        }
    }

    /** GET with a 2 s timeout, 2xx only, at most MAX_BYTES; null on any failure. */
    private String fetch(String url) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2))
                    .header("User-Agent", "booqi-seo-check").GET().build();
            HttpResponse<java.io.InputStream> res = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
            try (java.io.InputStream in = res.body()) {
                if (res.statusCode() / 100 != 2) return null;
                return new String(in.readNBytes(MAX_BYTES), java.nio.charset.StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}

package com.booksy.integration.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.business.api.SalonSlugs;
import com.booksy.platform.admin.FeatureFlagService;

/**
 * White-label booking page on the salon's own domain. The salon enters a domain, points a CNAME at
 * booqi, and "verify" checks that DNS. A domain is served (and gets a TLS certificate from the edge)
 * only when it is VERIFIED and the salon's plan still has the {@code white_label} flag.
 */
@Service
public class WhiteLabelService {

    public static final String FLAG = "white_label";
    static final Pattern HOST = Pattern.compile("^(?=.{4,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$");
    /** booqi's own names can never be claimed as a salon domain. */
    private static final List<String> RESERVED = List.of("getbooqi.tech", "booqi.az", "booqi.app", "localhost");

    private final JdbcTemplate jdbc;
    private final FeatureFlagService flags;
    private final DnsLookup dns;
    private final String cnameTarget;

    public WhiteLabelService(JdbcTemplate jdbc, FeatureFlagService flags, DnsLookup dns,
            @Value("${whitelabel.cname-target:custom.getbooqi.tech}") String cnameTarget) {
        this.jdbc = jdbc;
        this.flags = flags;
        this.dns = dns;
        this.cnameTarget = cnameTarget.trim().toLowerCase(Locale.ROOT);
    }

    /** Lower-case host without scheme, path, port or a trailing dot; 400 on anything that is not a public hostname. */
    static String normalise(String raw) {
        String d = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        d = d.replaceFirst("^https?://", "");
        int cut = d.indexOf('/');
        if (cut >= 0) d = d.substring(0, cut);
        if (d.endsWith(".")) d = d.substring(0, d.length() - 1);
        if (!HOST.matcher(d).matches() || d.matches("^[0-9.]+$")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a domain like book.mysalon.az");
        }
        for (String r : RESERVED) {
            if (d.equals(r) || d.endsWith("." + r)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This domain belongs to booqi");
            }
        }
        return d;
    }

    private void requirePlan(long businessId) {
        if (!flags.isEnabled(FLAG, businessId)) {
            throw new ResponseStatusException(HttpStatus.PAYMENT_REQUIRED, "white_label_not_in_plan");
        }
    }

    /** The salon's domain row and the DNS record to create; {@code available} says whether the plan has it. */
    public Map<String, Object> view(long businessId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("available", flags.isEnabled(FLAG, businessId));
        m.put("cnameTarget", cnameTarget);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT domain, status, verified_at, last_checked_at, last_error "
                + "FROM business_domains WHERE business_id = ?", businessId);
        if (rows.isEmpty()) {
            m.put("domain", null);
        } else {
            Map<String, Object> r = rows.get(0);
            m.put("domain", r.get("domain"));
            m.put("status", r.get("status"));
            m.put("verifiedAt", r.get("verified_at"));
            m.put("lastCheckedAt", r.get("last_checked_at"));
            m.put("lastError", r.get("last_error"));
        }
        return m;
    }

    public Map<String, Object> setDomain(long businessId, String raw) {
        requirePlan(businessId);
        String domain = normalise(raw);
        try {
            int n = jdbc.update("UPDATE business_domains SET domain = ?, status = 'PENDING', verified_at = NULL, "
                    + "last_checked_at = NULL, last_error = NULL, updated_at = NOW() WHERE business_id = ?", domain, businessId);
            if (n == 0) {
                jdbc.update("INSERT INTO business_domains (business_id, domain) VALUES (?, ?)", businessId, domain);
            }
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This domain is already connected to another salon");
        }
        return view(businessId);
    }

    public void remove(long businessId) {
        jdbc.update("DELETE FROM business_domains WHERE business_id = ?", businessId);
    }

    /** Looks the domain's DNS up now and records the result. */
    public Map<String, Object> verify(long businessId) {
        requirePlan(businessId);
        List<String> rows = jdbc.queryForList("SELECT domain FROM business_domains WHERE business_id = ?", String.class, businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Enter a domain first");
        String domain = rows.get(0);
        String error = check(domain);
        if (error == null) {
            jdbc.update("UPDATE business_domains SET status = 'VERIFIED', verified_at = COALESCE(verified_at, NOW()), "
                    + "last_checked_at = NOW(), last_error = NULL, updated_at = NOW() WHERE business_id = ?", businessId);
        } else {
            jdbc.update("UPDATE business_domains SET status = CASE WHEN status = 'VERIFIED' THEN 'VERIFIED' ELSE 'FAILED' END, "
                    + "last_checked_at = NOW(), last_error = ?, updated_at = NOW() WHERE business_id = ?", error, businessId);
        }
        return view(businessId);
    }

    /** Null when the domain points at booqi, else what is wrong (shown to the owner). */
    String check(String domain) {
        List<String> cnames = dns.cnames(domain);
        if (cnames.contains(cnameTarget)) return null;
        // Apex names and ALIAS/flattened records have no CNAME to show: same addresses as the target is enough.
        List<String> mine = dns.addresses(domain);
        List<String> target = dns.addresses(cnameTarget);
        if (!mine.isEmpty() && !target.isEmpty() && target.containsAll(mine)) return null;
        if (!cnames.isEmpty()) return "The domain points to " + cnames.get(0) + ", not to " + cnameTarget;
        if (mine.isEmpty()) return "The domain does not resolve yet. DNS changes can take a while; try again later";
        return "No CNAME to " + cnameTarget + " found";
    }

    /** Caddy's on-demand TLS question: certificate only for a verified domain of a salon whose plan has the feature. */
    public boolean allowed(String rawDomain) {
        String d;
        try {
            d = normalise(rawDomain);
        } catch (ResponseStatusException e) {
            return false;
        }
        List<Long> ids = jdbc.queryForList("SELECT business_id FROM business_domains WHERE LOWER(domain) = ? AND status = 'VERIFIED'",
                Long.class, d);
        return !ids.isEmpty() && flags.isEnabled(FLAG, ids.get(0));
    }

    /** What the web needs to serve a host as that salon's own page; empty for any host that is not a live custom domain. */
    public Optional<Map<String, Object>> resolve(String rawHost) {
        if (!allowed(rawHost)) return Optional.empty();
        String d = normalise(rawHost);
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT b.name, b.public_code, b.logo_url, b.brand_color "
                + "FROM business_domains d JOIN businesses b ON b.id = d.business_id "
                + "WHERE LOWER(d.domain) = ? AND b.status = 'ACTIVE'", d);
        if (rows.isEmpty()) return Optional.empty();
        Map<String, Object> r = rows.get(0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("domain", d);
        out.put("slug", SalonSlugs.slug((String) r.get("name"), String.valueOf(r.get("public_code"))));
        out.put("name", r.get("name"));
        out.put("logoUrl", r.get("logo_url"));
        String color = r.get("brand_color") == null ? null : String.valueOf(r.get("brand_color"));
        out.put("brandColor", color != null && color.matches("^#[0-9A-Fa-f]{6}$") ? color : null);
        return Optional.of(out);
    }
}

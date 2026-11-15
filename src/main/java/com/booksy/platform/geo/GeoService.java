package com.booksy.platform.geo;

import java.net.InetAddress;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import jakarta.servlet.http.HttpServletRequest;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Country and suggested language for a visitor, from the request's IP.
 *
 * Privacy: the IP is looked up in a local file and dropped. It is not logged, stored or
 * cached (a lookup is microseconds, so caching it would only mean keeping it).
 */
@Service
public class GeoService {

    public record Geo(String country, String suggestedLocale, String source, boolean active) {}

    private static final Pattern IP_LITERAL = Pattern.compile("^[0-9.]+$|^[0-9a-fA-F:]+$");
    private static final Map<String, String> LOCALE = Map.ofEntries(
            Map.entry("AZ", "az"), Map.entry("PL", "pl"),
            Map.entry("RU", "ru"), Map.entry("BY", "ru"), Map.entry("KZ", "ru"), Map.entry("KG", "ru"),
            Map.entry("UZ", "ru"), Map.entry("TJ", "ru"), Map.entry("AM", "ru"), Map.entry("GE", "ru"),
            Map.entry("UA", "ru"), Map.entry("MD", "ru"));

    private final CountryLookup lookup;
    private final JdbcTemplate jdbc;
    private final boolean trustLoopbackForwarded;
    // The set of live countries changes by admin action, not per request.
    private final Cache<String, Set<String>> activeCache =
            Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(60)).maximumSize(1).build();

    public GeoService(CountryLookup lookup, JdbcTemplate jdbc,
                      @Value("${geo.trust-loopback-forwarded:false}") boolean trustLoopbackForwarded) {
        this.lookup = lookup;
        this.jdbc = jdbc;
        this.trustLoopbackForwarded = trustLoopbackForwarded;
    }

    public Geo resolve(HttpServletRequest request) {
        String ip = clientIp(request.getRemoteAddr(), request.getHeader("X-Forwarded-For"), trustLoopbackForwarded);
        Optional<String> country = ip == null ? Optional.empty() : lookup.countryOf(ip);
        return toGeo(country.orElse(null));
    }

    Geo toGeo(String country) {
        if (country == null) return new Geo(null, null, "ip", false);
        // An active market gets its own language; anywhere else (or unknown) is English + Global.
        boolean active = activeCountries().contains(country);
        return new Geo(country, active ? localeFor(country) : "en", "ip", active);
    }

    static String localeFor(String country) {
        return country == null ? null : LOCALE.getOrDefault(country.toUpperCase(), "en");
    }

    private Set<String> activeCountries() {
        return activeCache.get("active", k -> {
            try {
                return jdbc.queryForList("SELECT code FROM supported_countries WHERE active = true", String.class)
                        .stream().map(String::toUpperCase).collect(Collectors.toSet());
            } catch (Exception e) {
                return Set.of();
            }
        });
    }

    /**
     * X-Forwarded-For is believed only when the TCP peer is our own proxy (Caddy / the web
     * container, on the private docker network). Loopback is a proxy only in dev, where the
     * flag is on; in prod a loopback peer is not an edge. Anything else uses the peer itself.
     */
    static String clientIp(String remoteAddr, String xff, boolean trustLoopback) {
        String peer = literal(remoteAddr);
        if (peer != null && xff != null && !xff.isBlank() && isTrustedProxy(peer, trustLoopback)) {
            int comma = xff.indexOf(',');
            String first = literal((comma > 0 ? xff.substring(0, comma) : xff).trim());
            if (first != null) return first;
        }
        return peer;
    }

    private static String literal(String s) {
        return s != null && IP_LITERAL.matcher(s.trim()).matches() ? s.trim() : null;
    }

    private static boolean isTrustedProxy(String ip, boolean trustLoopback) {
        try {
            InetAddress a = InetAddress.getByName(ip);
            return a.isSiteLocalAddress() || (trustLoopback && a.isLoopbackAddress());
        } catch (Exception e) {
            return false;
        }
    }
}

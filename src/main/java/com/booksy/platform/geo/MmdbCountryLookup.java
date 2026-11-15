package com.booksy.platform.geo;

import java.io.File;
import java.net.InetAddress;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import com.maxmind.geoip2.DatabaseReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Reads the DB-IP "IP to Country Lite" MMDB (scripts/update-geoip.sh) from GEOIP_DB_PATH.
 *
 * A missing or unreadable file is never fatal: every lookup answers empty and the apps
 * fall back to Accept-Language. The file is re-opened when it changes on disk (checked at
 * most every few minutes), so the monthly refresh needs no restart.
 */
@Component
public class MmdbCountryLookup implements CountryLookup {

    private static final Logger log = LoggerFactory.getLogger(MmdbCountryLookup.class);
    private static final long RECHECK_MS = 5 * 60_000L;

    private final String path;
    private final AtomicReference<DatabaseReader> reader = new AtomicReference<>();
    private volatile long loadedModified = -1;
    private volatile long lastCheck = 0;
    private volatile boolean warned = false;

    public MmdbCountryLookup(@Value("${geo.db-path:}") String path) {
        this.path = path == null ? "" : path.trim();
        reloadIfChanged(true);
    }

    @Override
    public Optional<String> countryOf(String ipLiteral) {
        reloadIfChanged(false);
        DatabaseReader r = reader.get();
        if (r == null || ipLiteral == null) return Optional.empty();
        try {
            return r.tryCountry(InetAddress.getByName(ipLiteral))
                    .map(c -> c.getCountry() == null ? null : c.getCountry().getIsoCode())
                    .filter(code -> code != null && code.length() == 2)
                    .map(String::toUpperCase);
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private synchronized void reloadIfChanged(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastCheck < RECHECK_MS) return;
        lastCheck = now;
        if (path.isEmpty()) return;
        File f = new File(path);
        if (!f.isFile()) {
            if (!warned) {
                log.warn("GEOIP_DB_PATH '{}' not found: IP geolocation disabled until it appears", path);
                warned = true;
            }
            return;
        }
        if (f.lastModified() == loadedModified) return;
        try {
            DatabaseReader next = new DatabaseReader.Builder(f).build();
            DatabaseReader old = reader.getAndSet(next);
            loadedModified = f.lastModified();
            warned = false;
            if (old != null) old.close();
            log.info("GeoIP database loaded from {}", path);
        } catch (Exception e) {
            log.warn("GeoIP database at '{}' could not be read ({}): IP geolocation disabled", path, e.toString());
        }
    }
}

package com.booksy.platform;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;

import java.util.TimeZone;

/**
 * Pins the JVM default time zone to UTC (#34).
 *
 * Every timestamp in the model is a zoneless {@code LocalDateTime} set from
 * {@code LocalDateTime.now()} and stored in {@code TIMESTAMP WITHOUT TIME ZONE}.
 * With the server on local time, {@code RefreshToken.expiresAt} comparisons and
 * appointment ordering shift across DST or a server-zone change. Forcing the JVM —
 * and, via {@code hibernate.jdbc.time_zone}, the JDBC layer — to UTC makes those
 * values unambiguous without migrating every column to {@code timestamptz}.
 *
 * Belt-and-braces: also set {@code TZ=UTC} / {@code -Duser.timezone=UTC} in the
 * container (see Dockerfile / docker-compose.yml) so the zone is right even before
 * Spring starts.
 */
@Configuration
@Slf4j
public class UtcTimeZoneConfig {

    @PostConstruct
    void forceUtc() {
        TimeZone previous = TimeZone.getDefault();
        TimeZone utc = TimeZone.getTimeZone("UTC");
        if (!utc.equals(previous)) {
            TimeZone.setDefault(utc);
            log.info("JVM default time zone pinned to UTC (was {})", previous.getID());
        }
    }
}

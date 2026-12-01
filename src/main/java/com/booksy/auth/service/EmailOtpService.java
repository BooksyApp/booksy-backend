package com.booksy.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.web.CodedStatusException;

/**
 * Six-digit email codes for SIGNUP_VERIFY and PASSWORD_RESET.
 *
 * Only an HMAC of the code is stored (keyed with a server secret, so a leaked table is not a
 * list of codes and cannot be brute-forced offline). A code lives {@code ttl} minutes and dies
 * after {@code maxAttempts} wrong guesses; a new one can be asked for once per cooldown, and at
 * most {@code hourlyPerEmail} times an hour per address and {@code hourlyPerIp} per IP.
 *
 * An address with no account still gets a row (user_id NULL, a random code nobody receives), so
 * the cooldown and the caps answer exactly as they would for a real account.
 */
@Slf4j
@Service
public class EmailOtpService {

    public enum Purpose { SIGNUP_VERIFY, PASSWORD_RESET }

    /** Outcome of a send request. {@code retryAfterSeconds} is the wait before the next one. */
    public record Issue(boolean sent, long retryAfterSeconds, String limit) {
        public boolean throttled() {
            return !sent;
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;
    private final byte[] pepper;

    private Clock clock = Clock.systemDefaultZone();

    /** Tests move time; a method, because the bean is a transactional proxy. */
    public void setClock(Clock clock) {
        this.clock = clock == null ? Clock.systemDefaultZone() : clock;
    }

    public Clock getClock() {
        return clock;
    }

    @Value("${auth.otp.ttl-minutes:10}")
    long ttlMinutes = 10;
    @Value("${auth.otp.max-attempts:5}")
    int maxAttempts = 5;
    @Value("${auth.otp.resend-cooldown-seconds:60}")
    long cooldownSeconds = 60;
    @Value("${auth.otp.hourly-per-email:5}")
    int hourlyPerEmail = 5;
    @Value("${auth.otp.hourly-per-ip:20}")
    int hourlyPerIp = 20;

    public EmailOtpService(JdbcTemplate jdbc, PlatformMessageApi messages,
                           @Value("${auth.otp.pepper:${jwt.secret:local-dev-only-secret-change-in-prod!!}}") String pepper) {
        this.jdbc = jdbc;
        this.messages = messages;
        this.pepper = pepper.getBytes(StandardCharsets.UTF_8);
    }

    public long ttlSeconds() {
        return ttlMinutes * 60;
    }

    public long cooldownSeconds() {
        return cooldownSeconds;
    }

    public int codeLength() {
        return 6;
    }

    /**
     * Issue a code for {@code email}. {@code userId} null = no account behind the address: a ghost
     * row is written (same throttling) and nothing is sent. {@code ip} null skips the IP cap.
     */
    @Transactional
    public Issue issue(String email, Long userId, Purpose purpose, String ip) {
        String address = normalize(email);
        LocalDateTime now = LocalDateTime.now(clock);

        LocalDateTime last = jdbc.queryForObject(
                "SELECT MAX(created_at) FROM email_otp_codes WHERE email = ? AND purpose = ?",
                LocalDateTime.class, address, purpose.name());
        if (last != null && last.plusSeconds(cooldownSeconds).isAfter(now)) {
            return new Issue(false, Math.max(1, Duration.between(now, last.plusSeconds(cooldownSeconds)).toSeconds()),
                    "COOLDOWN");
        }
        LocalDateTime hourAgo = now.minusHours(1);
        List<LocalDateTime> perEmail = jdbc.queryForList(
                "SELECT created_at FROM email_otp_codes WHERE email = ? AND created_at > ? ORDER BY created_at",
                LocalDateTime.class, address, hourAgo);
        if (perEmail.size() >= hourlyPerEmail) {
            return new Issue(false, untilFree(perEmail.get(0), now), "HOURLY_EMAIL");
        }
        if (ip != null && !ip.isBlank()) {
            List<LocalDateTime> perIp = jdbc.queryForList(
                    "SELECT created_at FROM email_otp_codes WHERE request_ip = ? AND created_at > ? ORDER BY created_at",
                    LocalDateTime.class, ip, hourAgo);
            if (perIp.size() >= hourlyPerIp) {
                return new Issue(false, untilFree(perIp.get(0), now), "HOURLY_IP");
            }
        }

        // One live code per address and purpose: a new one retires the old.
        jdbc.update("UPDATE email_otp_codes SET consumed_at = ? WHERE email = ? AND purpose = ? AND consumed_at IS NULL",
                Timestamp.valueOf(now), address, purpose.name());

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        jdbc.update("INSERT INTO email_otp_codes (email, user_id, purpose, code_hash, expires_at, request_ip, created_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                address, userId, purpose.name(), hash(address, purpose, code),
                Timestamp.valueOf(now.plusMinutes(ttlMinutes)), ip == null ? null : truncate(ip, 64), Timestamp.valueOf(now));
        if (userId != null) {
            messages.sendEmailCode(address, code, purpose.name(), ttlMinutes);
            log.info("Email code {} issued for user {}", purpose, userId);
        }
        return new Issue(true, cooldownSeconds, null);
    }

    /**
     * Check a code. Returns the account id on success (the code is used up). Wrong codes are
     * counted and survive the caller's rollback only when the caller does not roll back on
     * {@link ResponseStatusException} — all callers use noRollbackFor.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public long verify(String email, Purpose purpose, String code) {
        String address = normalize(email);
        LocalDateTime now = LocalDateTime.now(clock);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, user_id, code_hash, attempts, expires_at FROM email_otp_codes "
                        + "WHERE email = ? AND purpose = ? AND consumed_at IS NULL "
                        + "ORDER BY created_at DESC LIMIT 1 FOR UPDATE",
                address, purpose.name());
        if (rows.isEmpty()) {
            throw expired();
        }
        Map<String, Object> row = rows.get(0);
        long id = ((Number) row.get("id")).longValue();
        int attempts = ((Number) row.get("attempts")).intValue();
        LocalDateTime expiresAt = ((Timestamp) row.get("expires_at")).toLocalDateTime();
        Object userId = row.get("user_id");

        if (attempts >= maxAttempts) {
            throw tooManyAttempts();
        }
        if (!expiresAt.isAfter(now)) {
            throw expired();
        }
        String given = code == null ? "" : code.replaceAll("\\s", "");
        boolean ok = userId != null && given.matches("\\d{6}")
                && java.security.MessageDigest.isEqual(
                        hash(address, purpose, given).getBytes(StandardCharsets.UTF_8),
                        String.valueOf(row.get("code_hash")).getBytes(StandardCharsets.UTF_8));
        if (!ok) {
            int used = attempts + 1;
            jdbc.update("UPDATE email_otp_codes SET attempts = ? WHERE id = ?", used, id);
            if (used >= maxAttempts) {
                throw tooManyAttempts();
            }
            throw new CodedStatusException(HttpStatus.BAD_REQUEST, "The code is not correct", "OTP_INVALID",
                    Map.of("attemptsLeft", maxAttempts - used));
        }
        jdbc.update("UPDATE email_otp_codes SET consumed_at = ? WHERE id = ?", Timestamp.valueOf(now), id);
        return ((Number) userId).longValue();
    }

    /** Spent and expired codes are worth nothing a day later. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${auth.otp.purge-cron:0 45 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "emailOtpPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    @Transactional
    public void purge() {
        jdbc.update("DELETE FROM email_otp_codes WHERE created_at < ?",
                Timestamp.valueOf(LocalDateTime.now(clock).minusDays(1)));
    }

    /** A 429 for the resend paths, with how long to wait. */
    public static CodedStatusException throttled(Issue issue) {
        return new CodedStatusException(HttpStatus.TOO_MANY_REQUESTS, "Please wait before asking for another code",
                "OTP_RESEND_COOLDOWN", Map.of("retryAfterSeconds", issue.retryAfterSeconds(), "limit", issue.limit()));
    }

    private CodedStatusException expired() {
        return new CodedStatusException(HttpStatus.BAD_REQUEST, "The code has expired. Ask for a new one.", "OTP_EXPIRED");
    }

    private CodedStatusException tooManyAttempts() {
        return new CodedStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Too many wrong codes. Ask for a new one.", "OTP_TOO_MANY_ATTEMPTS");
    }

    private static long untilFree(LocalDateTime oldestInWindow, LocalDateTime now) {
        return Math.max(1, Duration.between(now, oldestInWindow.plusHours(1)).toSeconds());
    }

    static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase();
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }

    String hash(String email, Purpose purpose, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
            byte[] out = mac.doFinal((purpose.name() + "|" + email + "|" + code).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(out);
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 is required by the platform", e);
        }
    }
}

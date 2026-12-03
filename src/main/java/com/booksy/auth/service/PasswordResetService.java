package com.booksy.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.notification.api.PlatformMessageApi;

/**
 * Getting back into an account you have locked yourself out of.
 *
 * There was no way. The app's "Forgot password?" opened an alert saying so, and the server
 * had no route behind it either — so the only recovery was to register again under a
 * different address, abandoning every past booking.
 *
 * Two rules shape the design. The token is never stored, only its SHA-256, so a leaked
 * copy of the table is not a set of working links. And the request endpoint answers the
 * same way whether or not the address exists, because an endpoint that says "no such
 * account" is a tool for finding out who has one.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {

    // Setter-injected so hand-built instances in tests need not supply it.
    private com.booksy.platform.security.UserSessionState sessionState;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSessionState(com.booksy.platform.security.UserSessionState sessionState) {
        this.sessionState = sessionState;
    }

    // The in-app path: a six-digit code instead of a link. Optional for hand-built test instances.
    private EmailOtpService otp;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOtp(EmailOtpService otp) {
        this.otp = otp;
    }

    // Modules that care when an owner takes over an account they were given (assisted onboarding).
    private java.util.List<com.booksy.platform.security.PasswordSetListener> listeners = java.util.List.of();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setListeners(java.util.List<com.booksy.platform.security.PasswordSetListener> listeners) {
        this.listeners = listeners == null ? java.util.List.of() : listeners;
    }

    private void passwordSet(long userId) {
        for (var l : listeners) {
            try {
                l.onPasswordSet(userId);
            } catch (RuntimeException e) {
                log.warn("Password-set listener failed for user {}: {}", userId, e.toString());
            }
        }
    }

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final PlatformMessageApi messages;
    private final JdbcTemplate jdbc;

    /** Long enough that a link in an inbox is still good, short enough to be worth stealing. */
    @Value("${auth.password-reset.ttl-minutes:60}")
    private long ttlMinutes;

    /** Where the link points: the site this deployment runs on (SITE_URL), not a fixed host. */
    @Value("${auth.password-reset.link-base:${app.site-url}/reset-password}")
    private String linkBase;

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * Ask for a reset.
     *
     * Always reports success. The caller learns nothing about whether the address is
     * registered, which is the whole point.
     */
    @Transactional
    public void request(String email) {
        String address = email == null ? "" : email.trim().toLowerCase();
        if (address.isBlank()) return;

        User user = userRepository.findByEmail(address).orElse(null);
        if (user == null || Boolean.FALSE.equals(user.getIsActive())) {
            log.info("Password reset requested for an address with no active account");
            return;
        }

        // SEC-24: per-account throttle. The IP rate limit alone let anyone fill a victim's
        // inbox (and burn the mail quota) from a few addresses. At most one mail a minute
        // and five an hour per account; the caller still gets the same neutral answer.
        java.util.Map<String, Object> recent = jdbc.queryForMap(
                "SELECT COUNT(*) FILTER (WHERE created_at > NOW() - INTERVAL '1 minute') AS last_minute, "
                        + "COUNT(*) AS last_hour FROM password_reset_tokens "
                        + "WHERE user_id = ? AND created_at > NOW() - INTERVAL '1 hour'",
                user.getId());
        if (((Number) recent.get("last_minute")).intValue() >= 1 || ((Number) recent.get("last_hour")).intValue() >= 5) {
            log.info("Password reset for user {} throttled", user.getId());
            return;
        }

        // Any earlier link for this account stops working: two live links is one more than
        // anybody needs and one more chance for the wrong one to be used.
        jdbc.update("UPDATE password_reset_tokens SET used_at = NOW() "
                + "WHERE user_id = ? AND used_at IS NULL", user.getId());

        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);

        jdbc.update("INSERT INTO password_reset_tokens (user_id, token_hash, expires_at) VALUES (?, ?, ?)",
                user.getId(), sha256(token), LocalDateTime.now().plusMinutes(ttlMinutes));

        String link = linkBase + "?token=" + token;
        // Rendered in the account's language by the notification module.
        messages.sendPasswordReset(user.getEmail(), link, ttlMinutes);
        log.info("Password reset link issued for user {}", user.getId());
    }

    /**
     * Use the link.
     *
     * Everything signed in as this account is signed out: a password reset is usually
     * somebody taking their account back, and leaving the old sessions alive would defeat
     * the point.
     */
    @Transactional
    public void reset(String token, String newPassword) {
        if (newPassword == null || newPassword.length() < 8) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "New password must be at least 8 characters");
        }
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This reset link is not valid");
        }

        Long userId;
        try {
            userId = jdbc.queryForObject(
                    // Compared against the same clock that wrote expires_at (Java's), not the
                    // database's NOW(): with the JVM and the DB session in different zones a
                    // fresh link read as already expired.
                    "SELECT user_id FROM password_reset_tokens "
                            + "WHERE token_hash = ? AND used_at IS NULL AND expires_at > ?",
                    Long.class, sha256(token), LocalDateTime.now());
        } catch (Exception noRow) {
            userId = null;
        }
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "This reset link has expired or has already been used. Ask for a new one.");
        }

        User user = userRepository.findById(userId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "This reset link is not valid"));

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        // The lockout counter is part of being locked out; taking the account back clears it.
        user.setFailedLoginCount(0);
        // The link came to this inbox, so the address is proven (as with an emailed code).
        user.setEmailVerified(true);
        userRepository.save(user);

        jdbc.update("UPDATE password_reset_tokens SET used_at = NOW() WHERE token_hash = ?", sha256(token));
        refreshTokenRepository.deleteByUserId(user.getId());
        // Someone who had the account keeps nothing: their access token is refused too.
        if (sessionState != null) sessionState.revokeAll(user.getId());
        passwordSet(user.getId());
        log.info("Password reset completed for user {}", user.getId());
    }

    /**
     * The app's reset: mail a PASSWORD_RESET code. Same answer for any address (a ghost row
     * for one with no active account); only the cooldown can say "wait".
     */
    @Transactional
    public EmailOtpService.Issue requestCode(String email, String ip) {
        if (otp == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Email codes are not enabled");
        String address = email == null ? "" : email.trim().toLowerCase();
        if (address.isBlank() || !address.contains("@")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Email is required");
        }
        Long target = userRepository.findByEmail(address)
                .filter(u -> !Boolean.FALSE.equals(u.getIsActive()) && u.getDeletedAt() == null)
                .map(User::getId)
                .orElse(null);
        return otp.issue(address, target, EmailOtpService.Purpose.PASSWORD_RESET, ip);
    }

    /**
     * Use the code: new password, every session signed out, and (the code came to this
     * inbox) the address counts as verified.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public void resetWithCode(String email, String code, String newPassword) {
        if (otp == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Email codes are not enabled");
        if (newPassword == null || newPassword.length() < 8 || newPassword.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "New password must be 8–128 characters");
        }
        long userId = otp.verify(email, EmailOtpService.Purpose.PASSWORD_RESET, code);
        User user = userRepository.findById(userId).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "The code has expired. Ask for a new one."));
        user.setPasswordHash(passwordEncoder.encode(newPassword));
        user.setFailedLoginCount(0);
        user.setLockedUntil(null);
        user.setEmailVerified(true);
        userRepository.save(user);
        refreshTokenRepository.deleteByUserId(user.getId());
        if (sessionState != null) sessionState.revokeAll(user.getId());
        passwordSet(user.getId());
        log.info("Password reset by email code for user {}", user.getId());
    }

    /** Expired links pile up forever otherwise; nothing reads them after the day they die. */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${auth.password-reset.purge-cron:0 30 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "passwordResetPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    @Transactional
    public void purgeExpired() {
        int gone = jdbc.update("DELETE FROM password_reset_tokens WHERE expires_at < NOW() - INTERVAL '7 days'");
        if (gone > 0) log.debug("Purged {} expired password reset tokens", gone);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform", impossible);
        }
    }
}

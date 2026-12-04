package com.booksy.platform.impersonation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.api.AccessTokenApi;

/**
 * A-01: "Open as owner" across origins.
 *
 * The ops admin (admin.getbooqi.tech) cannot hand a token to the hub (getbooqi.tech/manage)
 * through storage, and a token in a URL would sit in browser history and proxy logs. So the
 * admin asks for a one-time code (60 s, single use, audited before it exists), opens
 * {@code <HUB_BASE_URL>/impersonate?code=…}, and the hub exchanges it for an access-only session
 * (no refresh token: it ends when the access token does).
 *
 * <p>Built in {@code com.booksy.platform.admin.ImpersonationConfig}.
 */
public class ImpersonationService {

    static final Duration TTL = Duration.ofSeconds(60);

    private final ImpersonationCodeStore store;
    private final AccessTokenApi accessTokens;
    private final JdbcTemplate jdbc;
    private final Auditor auditor;
    private final Clock clock;
    private final String hubBaseUrl;
    private final SecureRandom random = new SecureRandom();

    /** Writes the admin audit row (decoupled so tests need no admin service). */
    public interface Auditor {
        void audit(String actor, String action, String targetType, String targetId, String detail);
    }

    public ImpersonationService(ImpersonationCodeStore store, AccessTokenApi accessTokens, JdbcTemplate jdbc,
                                Auditor auditor, Clock clock, String hubBaseUrl) {
        this.store = store;
        this.accessTokens = accessTokens;
        this.jdbc = jdbc;
        this.auditor = auditor;
        this.clock = clock;
        String base = hubBaseUrl == null || hubBaseUrl.isBlank() ? "https://business.getbooqi.tech" : hubBaseUrl.trim();
        this.hubBaseUrl = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }

    /** A code to open the salon's owner account. */
    public Map<String, Object> codeForBusinessOwner(String actor, long businessId, String reason) {
        List<Long> owners = jdbc.queryForList(
                "SELECT owner_id FROM businesses WHERE id = ? AND owner_id IS NOT NULL", Long.class, businessId);
        if (owners.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This salon has no owner account");
        }
        return issue(actor, owners.get(0), businessId, reason);
    }

    /** A code to open a (non-admin) user's account. */
    public Map<String, Object> codeForUser(String actor, long userId, String reason) {
        return issue(actor, userId, null, reason);
    }

    /**
     * An account that owns or works in several salons: open the chosen one in the hub. The salon must be one of the
     * account's own (owner or active team), otherwise 400, so the picker cannot be used to enter another tenant.
     */
    public Map<String, Object> codeForUser(String actor, long userId, Long businessId, String reason) {
        if (businessId == null) return codeForUser(actor, userId, reason);
        Integer n = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM businesses WHERE id = ? AND owner_id = ?) "
                + "+ (SELECT COUNT(*) FROM staff WHERE business_id = ? AND user_id = ? AND is_active = TRUE)",
                Integer.class, businessId, userId, businessId, userId);
        if (n == null || n == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "This account is not part of that salon");
        }
        return issue(actor, userId, businessId, reason);
    }

    private Map<String, Object> issue(String actor, long userId, Long businessId, String reason) {
        if (reason == null || reason.trim().length() < 5) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Say why you are opening this account. It goes in the audit trail.");
        }
        List<Map<String, Object>> users = jdbc.queryForList("SELECT id, email, role FROM users WHERE id = ?", userId);
        if (users.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That account does not exist");
        }
        Map<String, Object> user = users.get(0);
        if ("ADMIN".equalsIgnoreCase(String.valueOf(user.get("role")))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Administrator accounts cannot be opened this way.");
        }
        byte[] raw = new byte[32];
        random.nextBytes(raw);
        String code = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        Instant expires = clock.instant().plus(TTL);
        auditor.audit(actor, "user.impersonate", "user", String.valueOf(userId),
                user.get("email") + (businessId == null ? "" : " (salon " + businessId + ")") + " — " + reason.trim());
        store.save(hash(code), userId, businessId, actor, reason.trim(), expires);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("expiresInSeconds", TTL.toSeconds());
        out.put("role", String.valueOf(user.get("role")));
        out.put("url", hubBaseUrl + "/impersonate?code=" + code);
        return out;
    }

    /** Trade a code for a session. 400 for an unknown, used or expired code — they look the same. */
    public Map<String, Object> exchange(String code) {
        if (code == null || code.isBlank() || code.length() > 100) {
            throw invalid();
        }
        ImpersonationCodeStore.Claim claim = store.consume(hash(code.trim()), clock.instant()).orElseThrow(this::invalid);
        String email;
        try {
            email = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, claim.userId());
        } catch (Exception e) {
            throw invalid();
        }
        // MULTI-ROLE: a salon was named -> open it in the salon panel; otherwise the account's own app.
        AccessTokenApi.IssuedToken issued = claim.businessId() != null
                ? accessTokens.issueFor(email, "hub", claim.businessId())
                : accessTokens.issueFor(email, null);
        if (issued == null || "ADMIN".equalsIgnoreCase(issued.role())) {
            throw invalid();
        }
        auditor.audit(claim.actor(), "user.impersonate.open", "user", String.valueOf(claim.userId()), issued.email());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accessToken", issued.token());
        out.put("userId", issued.userId());
        out.put("email", issued.email());
        out.put("role", issued.role());
        out.put("businessId", claim.businessId() != null ? claim.businessId() : issued.businessId());
        out.put("impersonatedBy", "booqi ops");
        return out;
    }

    private ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "This link has expired or was already used");
    }

    static String hash(String code) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

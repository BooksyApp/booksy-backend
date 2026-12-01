package com.booksy.platform.approval;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Founder rule 2026-12-02: a new salon is reviewed by booqi before it can use the product.
 * One place answers "may this person use the salon panel yet?" and "may customers see this salon?".
 *
 * <p>The approval belongs to the owner's organisation: a user with at least one APPROVED salon (as
 * owner or team member) is approved; otherwise the newest salon's status decides. A user with no
 * salon at all is not gated (null). Short caches; {@link #evict()} after every decision.
 */
@Component
public class SalonApprovalState {

    private static final Logger log = LoggerFactory.getLogger(SalonApprovalState.class);

    public static final String APPROVED = "APPROVED";
    public static final String PENDING = "PENDING";
    public static final String REJECTED = "REJECTED";
    public static final String SETTING = "business.approval_required";

    /** The status that gates a user, with the rejection reason when there is one. */
    public record UserStatus(String status, String rejectedReason) {
        public boolean blocked() {
            return status != null && !APPROVED.equals(status);
        }
    }

    private static final UserStatus NONE = new UserStatus(null, null);

    private final JdbcTemplate jdbc;
    private final Cache<Long, UserStatus> byUser = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(15)).maximumSize(20_000).build();
    private final Cache<String, String> byBusiness = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(15)).maximumSize(20_000).build();

    public SalonApprovalState(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The admin switch; on unless it is set to "false" (or unreadable: fail closed for new sign-ups only). */
    public boolean approvalRequired() {
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, SETTING);
            return v.isEmpty() || !"false".equalsIgnoreCase(String.valueOf(v.get(0)).trim());
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * The status a salon created now for {@code ownerId} starts in: APPROVED when the switch is off or the
     * owner already has an approved salon (a second salon or a branch), else PENDING.
     */
    public String initialStatusFor(Long ownerId) {
        return initialStatusFor(ownerId, null);
    }

    /** As above, not counting {@code newBusinessId} itself (it was just inserted with the column default). */
    public String initialStatusFor(Long ownerId, Long newBusinessId) {
        if (!approvalRequired()) return APPROVED;
        if (ownerId != null) {
            Integer approved = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE owner_id = ? AND approval_status = 'APPROVED' "
                    + "AND id <> ?", Integer.class, ownerId, newBusinessId == null ? -1L : newBusinessId);
            if (approved != null && approved > 0) return APPROVED;
        }
        return PENDING;
    }

    /** The gate status of a signed-in user (owner or team member); status null = no salon. */
    public UserStatus forUser(long userId) {
        UserStatus cached = byUser.getIfPresent(userId);
        if (cached != null) return cached;
        UserStatus s;
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT b.approval_status, b.rejected_reason FROM businesses b WHERE b.owner_id = ? "
                            + "OR b.id IN (SELECT st.business_id FROM staff st WHERE st.user_id = ?) "
                            + "ORDER BY (b.approval_status = 'APPROVED') DESC, b.id DESC LIMIT 1", userId, userId);
            s = rows.isEmpty() ? NONE
                    : new UserStatus(String.valueOf(rows.get(0).get("approval_status")), (String) rows.get(0).get("rejected_reason"));
        } catch (Exception e) {
            // Fail open: a lookup error must never lock every salon out of its panel.
            log.warn("Approval status of user {} unreadable: {}", userId, e.toString());
            return NONE;
        }
        byUser.put(userId, s);
        return s;
    }

    /** A salon's status by internal id or public UUID; null when there is no such salon. */
    public String forBusiness(Long id, UUID publicId) {
        String key = id != null ? "i" + id : "u" + publicId;
        String cached = byBusiness.getIfPresent(key);
        if (cached != null) return cached.isEmpty() ? null : cached;
        String s;
        try {
            List<String> rows = id != null
                    ? jdbc.queryForList("SELECT approval_status FROM businesses WHERE id = ?", String.class, id)
                    : jdbc.queryForList("SELECT approval_status FROM businesses WHERE public_id = ?", String.class, publicId);
            s = rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            log.warn("Approval status of business {} unreadable: {}", key, e.toString());
            return null;
        }
        byBusiness.put(key, s == null ? "" : s);
        return s;
    }

    public void evict() {
        byUser.invalidateAll();
        byBusiness.invalidateAll();
    }
}

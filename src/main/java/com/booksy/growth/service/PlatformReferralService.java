package com.booksy.growth.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.LoyaltyApi;
import com.booksy.growth.api.PlatformReferralApi;

/**
 * Referring someone to booqi, as opposed to referring them to one salon.
 *
 * The original programme (#32) hangs every code off a business: a customer had no code
 * until they had booked somewhere AND that salon had set up a referral template. That
 * makes the invite depend on the visit it is supposed to cause. Here every account —
 * customer or salon owner — has one code from the moment it exists.
 *
 * The reward is still paid in salon loyalty points, because that is the only currency the
 * product actually has. It is credited at the salon where the referred person books, which
 * is also the salon that gained the customer.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformReferralService implements PlatformReferralApi {

    private final JdbcTemplate jdbc;
    private final LoyaltyApi loyalty;
    private final SalonReferralService salons;

    /** The public share link: one per person, whoever opens it picks customer or salon. */
    @Value("${referral.link-base:https://getbooqi.tech/r/}")
    private String linkBase;

    @Value("${referral.platform.referrer-points:100}")
    private int defaultReferrerPoints;

    @Value("${referral.platform.new-user-points:50}")
    private int defaultNewUserPoints;

    /** Reward amounts are set in the admin (platform_settings); blank or unreadable means the configured default. */
    private int referrerPoints() {
        return setting("referral.referrer_points", defaultReferrerPoints);
    }

    private int newUserPoints() {
        return setting("referral.new_user_points", defaultNewUserPoints);
    }

    private int setting(String key, int fallback) {
        try {
            List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
            if (v.isEmpty() || v.get(0) == null || v.get(0).isBlank()) return fallback;
            int n = Integer.parseInt(v.get(0).trim());
            return n < 0 ? fallback : n;
        } catch (Exception ex) {
            return fallback;
        }
    }

    /**
     * This account's code, minted on first ask.
     *
     * Derived from the user id rather than random: it matches the V86 backfill exactly, so
     * an account created before and after that migration gets the same shape of code, and
     * uniqueness is a property of the arithmetic instead of a retry loop.
     */
    @Transactional
    public String codeFor(long userId) {
        List<String> existing = jdbc.queryForList(
                "SELECT referral_code FROM users WHERE id = ?", String.class, userId);
        if (!existing.isEmpty() && existing.get(0) != null && !existing.get(0).isBlank()) {
            return existing.get(0);
        }
        String code = generate(userId);
        jdbc.update("UPDATE users SET referral_code = ? WHERE id = ?", code, userId);
        return code;
    }

    static String generate(long userId) {
        long mixed = (userId * 2654435761L) % 4294967296L;
        return "BQ" + String.format("%08X", mixed);
    }

    /**
     * The one code, its share link, and how it is doing — split by what the invited person
     * signed up as. A bare code tells the referrer nothing.
     */
    public Map<String, Object> summaryFor(String email) {
        long userId = userIdOrThrow(email);
        String code = codeFor(userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", code);
        out.put("link", linkBase + code);
        out.put("referrerPoints", referrerPoints());
        out.put("newUserPoints", newUserPoints());
        // Customer figures keep their original names: older clients read them.
        out.put("pending", count(userId, "PENDING"));
        out.put("qualified", count(userId, "QUALIFIED"));
        Integer earned = jdbc.queryForObject(
                "SELECT COALESCE(SUM(reward_points), 0) FROM platform_referrals "
                + "WHERE referrer_user_id = ? AND type = 'CUSTOMER' AND status = 'QUALIFIED'",
                Integer.class, userId);
        out.put("pointsEarned", earned == null ? 0 : earned);

        Map<String, Object> customers = new LinkedHashMap<>();
        customers.put("signedUp", countType(userId, "CUSTOMER"));
        customers.put("booked", count(userId, "QUALIFIED"));
        out.put("customers", customers);

        Map<String, Object> salonStats = new LinkedHashMap<>();
        salonStats.put("signedUp", countType(userId, "SALON"));
        Integer paying = jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_referrals pr WHERE pr.referrer_user_id = ? AND pr.type = 'SALON' "
                + "AND EXISTS (SELECT 1 FROM referral_usages u WHERE u.referred_business_id = pr.referred_business_id "
                + "AND u.status = 'REWARDED')", Integer.class, userId);
        salonStats.put("paying", paying == null ? 0 : paying);
        salonStats.put("freeMonths", paying == null ? 0 : paying);
        out.put("salons", salonStats);

        // Who they invited, and where each one got to. Names only — an invite list is not
        // a contact export.
        out.put("invites", jdbc.queryForList(
                "SELECT COALESCE(NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), ''), 'A friend') AS name, "
                + "pr.type, pr.status, pr.reward_points, pr.created_at, pr.qualified_at "
                + "FROM platform_referrals pr JOIN users u ON u.id = pr.referred_user_id "
                + "WHERE pr.referrer_user_id = ? ORDER BY pr.created_at DESC LIMIT 50",
                userId));
        return out;
    }

    /**
     * Who owns this code. The primary code, a retired one kept as an alias, and a salon's
     * old invite code all resolve, so every link ever shared keeps working.
     */
    public Long resolveReferrer(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) return null;
        String code = rawCode.trim().toUpperCase();
        List<Long> ids = jdbc.queryForList(
                "SELECT user_id FROM ("
                + "SELECT id AS user_id, 1 AS pri FROM users WHERE UPPER(referral_code) = ? "
                + "UNION ALL SELECT user_id, 2 FROM referral_aliases WHERE UPPER(alias_code) = ? "
                + "UNION ALL SELECT b.owner_id, 3 FROM referral_codes rc JOIN businesses b ON b.id = rc.business_id "
                + "WHERE UPPER(rc.code) = ? AND rc.type = 'BUSINESS_REFERRAL' AND rc.status = 'ACTIVE' "
                + "AND b.owner_id IS NOT NULL) r ORDER BY pri LIMIT 1",
                Long.class, code, code, code);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** The first name behind a code, for the landing page ("Aysel invited you"). Null if unknown. */
    public String referrerFirstName(String rawCode) {
        Long id = resolveReferrer(rawCode);
        if (id == null) return null;
        List<String> names = jdbc.queryForList("SELECT first_name FROM users WHERE id = ?", String.class, id);
        return names.isEmpty() || names.get(0) == null || names.get(0).isBlank() ? "" : names.get(0).trim();
    }

    /**
     * Records that {@code referredUserId} signed up with {@code rawCode} as a CUSTOMER or a
     * SALON. The referred identity is always the account just created or the verified
     * principal — never a value from the request.
     */
    @Transactional
    public Map<String, Object> record(long referredUserId, String rawCode, String type, Long referredBusinessId) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a code");
        }
        if (!"CUSTOMER".equals(type) && !"SALON".equals(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown referral type");
        }
        String code = rawCode.trim().toUpperCase();
        Long referrer = resolveReferrer(code);
        if (referrer == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That code does not exist");
        }
        if (referrer == referredUserId) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You cannot use your own code");
        }
        Integer already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_referrals WHERE referred_user_id = ?", Integer.class, referredUserId);
        if (already != null && already > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You have already used a referral code");
        }
        jdbc.update("INSERT INTO platform_referrals (referrer_user_id, referred_user_id, code, type, referred_business_id) "
                + "VALUES (?, ?, ?, ?, ?)", referrer, referredUserId, code, type, referredBusinessId);
        if ("SALON".equals(type) && referredBusinessId != null) {
            // The referrer's free month rides on the existing salon-invite usage.
            salons.recordUsage(referrer, referredBusinessId, referredUserId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accepted", true);
        out.put("type", type);
        out.put("newUserPoints", "CUSTOMER".equals(type) ? newUserPoints() : 0);
        return out;
    }

    /** Sign-up path: a referral problem must never fail the registration that carries it. */
    @Override
    public void recordSignup(long userId, String code, boolean salon, Long businessId) {
        if (code == null || code.isBlank()) return;
        try {
            record(userId, code, salon ? "SALON" : "CUSTOMER", salon ? businessId : null);
        } catch (Exception e) {
            log.info("Referral code not recorded at sign-up for user {}: {}", userId, e.getMessage());
        }
    }

    /**
     * Attaches a friend's code to this account. Only before their first booking: the code
     * is a reason to try booqi, not a discount applied retroactively.
     */
    @Transactional
    public Map<String, Object> redeem(String email, String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a code");
        }
        long userId = userIdOrThrow(email);
        Integer booked = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE LOWER(client_email) = LOWER(?)", Integer.class, email);
        if (booked != null && booked > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A referral code can only be used before your first booking");
        }
        Map<String, Object> out = record(userId, rawCode, "CUSTOMER", null);
        out.put("message", "Code accepted. Your points land after your first appointment.");
        return out;
    }

    @Override
    @Transactional
    public void qualifyOnFirstBooking(String customerEmail, long businessId) {
        try {
            List<Long> userIds = jdbc.queryForList(
                    "SELECT id FROM users WHERE LOWER(email) = LOWER(?)", Long.class, customerEmail);
            if (userIds.isEmpty()) return;
            List<Map<String, Object>> pending = jdbc.queryForList(
                    "SELECT id, referrer_user_id FROM platform_referrals "
                    + "WHERE referred_user_id = ? AND status = 'PENDING' AND type = 'CUSTOMER'",
                    userIds.get(0));
            if (pending.isEmpty()) return;

            long referralId = ((Number) pending.get(0).get("id")).longValue();
            long referrerUserId = ((Number) pending.get(0).get("referrer_user_id")).longValue();

            jdbc.update("UPDATE platform_referrals SET status = 'QUALIFIED', qualified_at = now(), "
                    + "business_id = ?, reward_points = ? WHERE id = ?",
                    businessId, referrerPoints(), referralId);

            // Points live on a client record, so the referrer needs one at this salon. They
            // earned the salon a customer; a balance they cannot spend is not a reward.
            creditIfPossible(referrerUserId, businessId, referrerPoints(), "Referral reward");
            creditIfPossible(userIds.get(0), businessId, newUserPoints(), "Welcome referral bonus");
        } catch (Exception e) {
            log.warn("Could not settle platform referral for {}: {}", com.booksy.platform.LogMask.email(customerEmail), e.toString());
        }
    }

    private void creditIfPossible(long userId, long businessId, int points, String reason) {
        if (points <= 0) return;
        try {
            List<String> emails = jdbc.queryForList("SELECT email FROM users WHERE id = ?", String.class, userId);
            if (emails.isEmpty()) return;
            List<Long> clientIds = jdbc.queryForList(
                    "SELECT id FROM clients WHERE LOWER(email) = LOWER(?) AND business_id = ? "
                    + "AND status NOT IN ('DELETED','ERASED') LIMIT 1",
                    Long.class, emails.get(0), businessId);
            if (clientIds.isEmpty()) return;   // no record at this salon yet — nothing to credit
            loyalty.creditPoints(businessId, clientIds.get(0), points, reason);
        } catch (Exception e) {
            log.warn("Referral points could not be credited to user {}: {}", userId, e.toString());
        }
    }

    private int count(long userId, String status) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_referrals WHERE referrer_user_id = ? AND type = 'CUSTOMER' AND status = ?",
                Integer.class, userId, status);
        return n == null ? 0 : n;
    }

    private int countType(long userId, String type) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_referrals WHERE referrer_user_id = ? AND type = ?",
                Integer.class, userId, type);
        return n == null ? 0 : n;
    }

    private long userIdOrThrow(String email) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", Long.class, email);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account not found");
        return ids.get(0);
    }

    @Override
    @Transactional
    public SalonReward markSalonBecamePaying(long referredBusinessId) {
        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "UPDATE referral_usages u SET status = 'REWARDED', rewarded_at = NOW(), notes = NULL "
                    + "FROM referral_codes c WHERE c.id = u.referral_code_id AND c.type = 'BUSINESS_REFERRAL' "
                    + "AND c.reward_tier = 'FREE_MONTH' AND u.referred_business_id = ? AND u.status = 'PENDING' "
                    + "RETURNING u.id, u.business_id AS referrer", referredBusinessId);
            if (rows.isEmpty()) return null;
            jdbc.update("UPDATE platform_referrals SET status = 'QUALIFIED', qualified_at = NOW() "
                    + "WHERE type = 'SALON' AND referred_business_id = ? AND status = 'PENDING'", referredBusinessId);
            return new SalonReward(((Number) rows.get(0).get("id")).longValue(),
                    ((Number) rows.get(0).get("referrer")).longValue());
        } catch (Exception e) {
            log.warn("Could not mark salon referral paying for business {}: {}", referredBusinessId, e.toString());
            return null;
        }
    }

    @Override
    public void markSalonRewardApplied(long usageId) {
        jdbc.update("UPDATE referral_usages SET reward_applied_at = NOW() WHERE id = ? AND reward_applied_at IS NULL", usageId);
    }
}

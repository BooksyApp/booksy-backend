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

    @Value("${referral.platform.referrer-points:100}")
    private int referrerPoints;

    @Value("${referral.platform.new-user-points:50}")
    private int newUserPoints;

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

    /** The code, the share text, and how it is doing. A bare code tells the referrer nothing. */
    public Map<String, Object> summaryFor(String email) {
        long userId = userIdOrThrow(email);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", codeFor(userId));
        out.put("referrerPoints", referrerPoints);
        out.put("newUserPoints", newUserPoints);
        out.put("pending", count(userId, "PENDING"));
        out.put("qualified", count(userId, "QUALIFIED"));
        Integer earned = jdbc.queryForObject(
                "SELECT COALESCE(SUM(reward_points), 0) FROM platform_referrals "
                + "WHERE referrer_user_id = ? AND status = 'QUALIFIED'",
                Integer.class, userId);
        out.put("pointsEarned", earned == null ? 0 : earned);
        // Who they invited, and where each one got to. Names only — an invite list is not
        // a contact export.
        out.put("invites", jdbc.queryForList(
                "SELECT COALESCE(NULLIF(TRIM(CONCAT(u.first_name, ' ', u.last_name)), ''), 'A friend') AS name, "
                + "pr.status, pr.reward_points, pr.created_at, pr.qualified_at "
                + "FROM platform_referrals pr JOIN users u ON u.id = pr.referred_user_id "
                + "WHERE pr.referrer_user_id = ? ORDER BY pr.created_at DESC LIMIT 50",
                userId));
        return out;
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
        String code = rawCode.trim().toUpperCase();
        long userId = userIdOrThrow(email);

        List<Long> referrer = jdbc.queryForList(
                "SELECT id FROM users WHERE UPPER(referral_code) = ?", Long.class, code);
        if (referrer.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That code does not exist");
        }
        if (referrer.get(0) == userId) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You cannot use your own code");
        }
        Integer already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM platform_referrals WHERE referred_user_id = ?", Integer.class, userId);
        if (already != null && already > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You have already used a referral code");
        }
        Integer booked = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE LOWER(client_email) = LOWER(?)", Integer.class, email);
        if (booked != null && booked > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "A referral code can only be used before your first booking");
        }

        jdbc.update("INSERT INTO platform_referrals (referrer_user_id, referred_user_id, code) VALUES (?, ?, ?)",
                referrer.get(0), userId, code);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accepted", true);
        out.put("newUserPoints", newUserPoints);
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
                    + "WHERE referred_user_id = ? AND status = 'PENDING'",
                    userIds.get(0));
            if (pending.isEmpty()) return;

            long referralId = ((Number) pending.get(0).get("id")).longValue();
            long referrerUserId = ((Number) pending.get(0).get("referrer_user_id")).longValue();

            jdbc.update("UPDATE platform_referrals SET status = 'QUALIFIED', qualified_at = now(), "
                    + "business_id = ?, reward_points = ? WHERE id = ?",
                    businessId, referrerPoints, referralId);

            // Points live on a client record, so the referrer needs one at this salon. They
            // earned the salon a customer; a balance they cannot spend is not a reward.
            creditIfPossible(referrerUserId, businessId, referrerPoints, "Referral reward");
            creditIfPossible(userIds.get(0), businessId, newUserPoints, "Welcome referral bonus");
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
                "SELECT COUNT(*) FROM platform_referrals WHERE referrer_user_id = ? AND status = ?",
                Integer.class, userId, status);
        return n == null ? 0 : n;
    }

    private long userIdOrThrow(String email) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", Long.class, email);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account not found");
        return ids.get(0);
    }
}

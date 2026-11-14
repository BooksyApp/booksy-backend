package com.booksy.growth.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.SalonReferralApi;
import com.booksy.subscription.api.PlanGrantApi;

/**
 * A salon inviting another salon. Reuses the owner's account referral code (the same
 * {@code BQ...} code {@link PlatformReferralService} mints), so a salon has one code to share.
 *
 * <p>The reward is one free month of Pro for BOTH salons once the referred salon has
 * completed its first {@value #BOOKINGS_REQUIRED} bookings. It is settled by a sweep and on
 * every read, not hooked into each of the many places an appointment becomes COMPLETED, so
 * it cannot be missed and cannot fail a booking. Rewarding is idempotent: the status flip is
 * the guard.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SalonReferralService implements SalonReferralApi {

    public static final int BOOKINGS_REQUIRED = 10;

    private final JdbcTemplate jdbc;
    private final PlatformReferralService accountCodes;
    private final PlanGrantApi grants;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    @Override
    @Transactional
    public boolean linkReferredSalon(long referredBusinessId, long newOwnerUserId, String rawCode) {
        try {
            if (rawCode == null || rawCode.isBlank()) return false;
            String code = rawCode.trim().toUpperCase();
            List<Long> referrerUsers = jdbc.queryForList(
                    "SELECT id FROM users WHERE UPPER(referral_code) = ?", Long.class, code);
            if (referrerUsers.isEmpty() || referrerUsers.get(0) == newOwnerUserId) return false;
            List<Long> referrerBusiness = jdbc.queryForList(
                    "SELECT id FROM businesses WHERE owner_id = ? AND parent_business_id IS NULL "
                    + "ORDER BY id LIMIT 1", Long.class, referrerUsers.get(0));
            if (referrerBusiness.isEmpty() || referrerBusiness.get(0) == referredBusinessId) return false;
            int rows = jdbc.update(
                    "INSERT INTO salon_referrals (referrer_business_id, referred_business_id, code, bookings_required) "
                    + "VALUES (?, ?, ?, ?) ON CONFLICT (referred_business_id) DO NOTHING",
                    referrerBusiness.get(0), referredBusinessId, code, BOOKINGS_REQUIRED);
            return rows > 0;
        } catch (Exception e) {
            log.warn("Could not link salon referral for business {}: {}", referredBusinessId, e.toString());
            return false;
        }
    }

    /** Every few minutes: reward any pending referral whose salon has reached the target. */
    @Scheduled(cron = "${referral.salon.sweep-cron:0 */10 * * * *}")
    public void sweep() {
        try {
            for (Long id : jdbc.queryForList(
                    "SELECT id FROM salon_referrals WHERE status = 'PENDING'", Long.class)) {
                // Each referral in its own transaction: one bad row must not undo the others.
                try {
                    tx.execute(status -> settle(id));
                } catch (Exception e) {
                    log.warn("Salon referral {} could not be settled: {}", id, e.toString());
                }
            }
        } catch (Exception e) {
            log.warn("Salon referral sweep failed: {}", e.toString());
        }
    }

    /**
     * Rewards one referral if its salon has completed enough bookings. Returns true when this
     * call paid it out; a second call for the same referral returns false.
     */
    @Transactional
    public boolean settle(long referralId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT referrer_business_id, referred_business_id, bookings_required FROM salon_referrals "
                + "WHERE id = ? AND status = 'PENDING'", referralId);
        if (rows.isEmpty()) return false;
        long referrer = ((Number) rows.get(0).get("referrer_business_id")).longValue();
        long referred = ((Number) rows.get(0).get("referred_business_id")).longValue();
        int required = ((Number) rows.get(0).get("bookings_required")).intValue();
        if (completedBookings(referred) < required) return false;

        // The status flip is the lock: only the call that flips it pays.
        int flipped = jdbc.update("UPDATE salon_referrals SET status = 'REWARDED', rewarded_at = now() "
                + "WHERE id = ? AND status = 'PENDING'", referralId);
        if (flipped == 0) return false;
        long referrerGrant = grants.grantFreeMonth(referrer, "REFERRAL", "Referral reward: invited a salon");
        long referredGrant = grants.grantFreeMonth(referred, "REFERRAL", "Referral reward: joined by invitation");
        jdbc.update("UPDATE salon_referrals SET referrer_grant_id = ?, referred_grant_id = ? WHERE id = ?",
                referrerGrant, referredGrant, referralId);
        log.info("Salon referral {} rewarded: businesses {} and {} each get a free month", referralId, referrer, referred);
        return true;
    }

    /** Settles whatever this salon is party to, then reports. */
    @Transactional
    public Map<String, Object> summaryFor(long businessId) {
        for (Long id : jdbc.queryForList(
                "SELECT id FROM salon_referrals WHERE status = 'PENDING' "
                + "AND (referrer_business_id = ? OR referred_business_id = ?)", Long.class, businessId, businessId)) {
            settle(id);
        }
        List<Long> owner = jdbc.queryForList("SELECT owner_id FROM businesses WHERE id = ?", Long.class, businessId);
        if (owner.isEmpty() || owner.get(0) == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", accountCodes.codeFor(owner.get(0)));
        out.put("bookingsRequired", BOOKINGS_REQUIRED);
        out.put("rewardDescription", "1 free month of Pro for you and for the salon you invite");

        List<Map<String, Object>> invited = new ArrayList<>();
        int rewarded = 0;
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT r.status, r.created_at, r.rewarded_at, r.bookings_required, b.name, r.referred_business_id "
                + "FROM salon_referrals r JOIN businesses b ON b.id = r.referred_business_id "
                + "WHERE r.referrer_business_id = ? ORDER BY r.id DESC LIMIT 100", businessId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", r.get("name"));
            row.put("status", r.get("status"));
            row.put("createdAt", r.get("created_at"));
            row.put("rewardedAt", r.get("rewarded_at"));
            row.put("completedBookings", Math.min(
                    completedBookings(((Number) r.get("referred_business_id")).longValue()),
                    ((Number) r.get("bookings_required")).intValue()));
            row.put("bookingsRequired", r.get("bookings_required"));
            if ("REWARDED".equals(r.get("status"))) rewarded++;
            invited.add(row);
        }
        out.put("invited", invited);
        out.put("freeMonthsEarned", rewarded);

        List<Map<String, Object>> mine = jdbc.queryForList(
                "SELECT r.status, r.rewarded_at, r.bookings_required, rb.name AS referrer_name "
                + "FROM salon_referrals r JOIN businesses rb ON rb.id = r.referrer_business_id "
                + "WHERE r.referred_business_id = ?", businessId);
        if (mine.isEmpty()) {
            out.put("referredBy", null);
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", mine.get(0).get("referrer_name"));
            m.put("status", mine.get(0).get("status"));
            m.put("rewardedAt", mine.get(0).get("rewarded_at"));
            m.put("completedBookings", Math.min(completedBookings(businessId),
                    ((Number) mine.get(0).get("bookings_required")).intValue()));
            m.put("bookingsRequired", mine.get(0).get("bookings_required"));
            out.put("referredBy", m);
        }
        return out;
    }

    int completedBookings(long businessId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE business_id = ? AND status = 'COMPLETED'",
                Integer.class, businessId);
        return n == null ? 0 : n;
    }
}

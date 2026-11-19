package com.booksy.growth.service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Salon → salon referral ("Salon dəvət et"): every salon has one BUSINESS_REFERRAL code. A new
 * salon claims it right after signing up (hub register, or the web for-business link with
 * {@code ?ref=}); the referrer earns a free month of the Salon plan once the new salon has
 * completed a real appointment. Rewards earned before paid plans start (T0,
 * {@code booqi.billing.paid-plans-start-at}) are held as credits and applied at T0.
 *
 * Distinct from the salon's client programme (UNIVERSAL / CLIENT_REFERRAL codes, paid in loyalty
 * points) and from a person's own booqi code ({@code users.referral_code}).
 */
@Service
@Slf4j
public class SalonReferralService {

    /** How long after its own signup a salon may still claim who referred it. */
    static final int CLAIM_WINDOW_DAYS = 30;

    private final JdbcTemplate jdbc;
    private final ReferralService referrals;
    private final String paidPlansStartAt;

    public SalonReferralService(JdbcTemplate jdbc, ReferralService referrals,
            @Value("${booqi.billing.paid-plans-start-at:}") String paidPlansStartAt) {
        this.jdbc = jdbc;
        this.referrals = referrals;
        this.paidPlansStartAt = paidPlansStartAt == null ? "" : paidPlansStartAt.trim();
    }

    /**
     * The salon's invite card: its code (created on first ask) and what it has earned. Not one
     * transaction: a lost create race is retried as a read, which an aborted transaction could not.
     */
    public Map<String, Object> card(long businessId) {
        Map<String, Object> code = codeFor(businessId);
        Map<String, Object> stats = jdbc.queryForMap(
                "SELECT COUNT(*) AS invited, "
                + "COUNT(*) FILTER (WHERE u.status = 'REWARDED') AS qualified, "
                + "COUNT(*) FILTER (WHERE u.status = 'REWARDED' AND u.reward_applied_at IS NOT NULL) AS applied "
                + "FROM referral_usages u WHERE u.referral_code_id = ?", code.get("id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", code.get("id"));
        out.put("businessId", businessId);
        out.put("code", code.get("code"));
        out.put("rewardTier", code.get("rewardTier"));
        out.put("invited", ((Number) stats.get("invited")).intValue());
        out.put("qualified", ((Number) stats.get("qualified")).intValue());
        out.put("monthsEarned", ((Number) stats.get("qualified")).intValue());
        out.put("monthsApplied", ((Number) stats.get("applied")).intValue());
        out.put("paidPlansStarted", paidPlansStarted());
        return out;
    }

    Map<String, Object> codeFor(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT code FROM referral_codes WHERE business_id = ? AND type = 'BUSINESS_REFERRAL' "
                + "AND status = 'ACTIVE' ORDER BY id LIMIT 1", businessId);
        if (!rows.isEmpty()) return referrals.findByCode(String.valueOf(rows.get(0).get("code")));
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE id = ?", Integer.class, businessId);
        if (exists == null || exists == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such business");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("businessId", businessId);
        body.put("ownerId", businessId);   // BUSINESS_REFERRAL: the owner is the salon itself
        body.put("type", "BUSINESS_REFERRAL");
        body.put("rewardTier", "FREE_MONTH");
        body.put("description", "Invite a salon");
        body.put("code", "S" + UUID.randomUUID().toString().replace("-", "").substring(0, 7).toUpperCase());
        try {
            return referrals.createCode(body);
        } catch (DuplicateKeyException race) {   // uq_referral_code_salon_invite: another request won
            return codeFor(businessId);
        }
    }

    /**
     * The new salon {@code businessId} says it was invited with {@code code}. Records a PENDING
     * usage; the reward follows when the new salon completes an appointment.
     */
    @Transactional
    public Map<String, Object> claim(long businessId, String rawCode) {
        String code = rawCode == null ? "" : rawCode.trim();
        if (code.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "code is required");
        Map<String, Object> c = referrals.findByCode(code);
        if (!"BUSINESS_REFERRAL".equals(c.get("type")) || !"ACTIVE".equals(c.get("status"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral code not found");
        }
        long referrer = ((Number) c.get("businessId")).longValue();
        Map<String, Object> self = jdbc.queryForMap(
                "SELECT owner_id, created_at >= NOW() - (? || ' days')::interval AS recent FROM businesses WHERE id = ?",
                CLAIM_WINDOW_DAYS, businessId);
        Long referrerOwner = jdbc.query("SELECT owner_id FROM businesses WHERE id = ?",
                rs -> rs.next() ? (Long) rs.getObject(1, Long.class) : null, referrer);
        Object owner = self.get("owner_id");
        if (referrer == businessId || (owner != null && referrerOwner != null
                && ((Number) owner).longValue() == referrerOwner)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A salon cannot invite itself");
        }
        if (!Boolean.TRUE.equals(self.get("recent"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "An invite can only be claimed within " + CLAIM_WINDOW_DAYS + " days of signing up");
        }
        try {
            jdbc.update("INSERT INTO referral_usages (referral_code_id, business_id, used_by_user_id, "
                    + "referred_business_id, status) VALUES (?, ?, ?, ?, 'PENDING')",
                    c.get("id"), referrer, owner == null ? 0L : ((Number) owner).longValue(), businessId);
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This salon has already been invited");
        }
        jdbc.update("UPDATE referral_codes SET current_uses = current_uses + 1, updated_at = NOW() WHERE id = ?",
                c.get("id"));
        // The single referral ledger: this signup counts as a SALON referral of the code's owner.
        if (owner != null && referrerOwner != null) {
            jdbc.update("INSERT INTO platform_referrals (referrer_user_id, referred_user_id, code, type, referred_business_id) "
                    + "VALUES (?, ?, ?, 'SALON', ?) ON CONFLICT (referred_user_id) DO NOTHING",
                    referrerOwner, ((Number) owner).longValue(), code.toUpperCase(), businessId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("claimed", true);
        out.put("businessId", businessId);
        return out;
    }

    /**
     * A salon signed up through {@code referrerUserId}'s code: queue the referrer's free month.
     * The referrer's salon invite code is created if needed; a referrer with no salon of their
     * own (a customer inviting a salon) simply has no free month to earn. Never throws.
     */
    @Transactional
    public void recordUsage(long referrerUserId, long referredBusinessId, long referredOwnerId) {
        try {
            List<Long> mine = jdbc.queryForList(
                    "SELECT id FROM businesses WHERE owner_id = ? AND id <> ? ORDER BY id LIMIT 1",
                    Long.class, referrerUserId, referredBusinessId);
            if (mine.isEmpty()) return;
            Object codeId = codeFor(mine.get(0)).get("id");
            jdbc.update("INSERT INTO referral_usages (referral_code_id, business_id, used_by_user_id, "
                    + "referred_business_id, status) VALUES (?, ?, ?, ?, 'PENDING')",
                    codeId, mine.get(0), referredOwnerId, referredBusinessId);
            jdbc.update("UPDATE referral_codes SET current_uses = current_uses + 1, updated_at = NOW() WHERE id = ?",
                    codeId);
        } catch (DuplicateKeyException e) {
            log.info("Salon {} was already invited", referredBusinessId);
        } catch (RuntimeException e) {
            log.warn("Salon referral usage not recorded for business {}: {}", referredBusinessId, e.toString());
        }
    }

    /** Daily: settle pending salon invites, then apply credits if paid plans have started. */
    @Scheduled(cron = "${referral.salon.settle-cron:0 20 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "salonReferralSettle", lockAtMostFor = "PT30M",
            lockAtLeastFor = "PT1M")
    public void settle() {
        List<Long> pending = jdbc.queryForList(
                "SELECT u.id FROM referral_usages u JOIN referral_codes c ON c.id = u.referral_code_id "
                + "WHERE c.type = 'BUSINESS_REFERRAL' AND u.status = 'PENDING'", Long.class);
        for (Long id : pending) {
            try {
                referrals.process(id);
            } catch (RuntimeException e) {
                log.warn("salon referral usage {} not settled: {}", id, e.getMessage());
            }
        }
        if (paidPlansStarted()) {
            int n = referrals.applySalonCredits();
            if (n > 0) log.info("Applied {} salon-referral free month(s)", n);
        }
    }

    boolean paidPlansStarted() {
        if (paidPlansStartAt.isEmpty()) return false;
        try {
            return !LocalDate.now().isBefore(LocalDate.parse(paidPlansStartAt.substring(0, 10)));
        } catch (DateTimeParseException | StringIndexOutOfBoundsException e) {
            log.warn("booqi.billing.paid-plans-start-at is not a date: {}", paidPlansStartAt);
            return false;
        }
    }
}

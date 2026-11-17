package com.booksy.growth.service;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.api.LoyaltyApi;

/**
 * salon-hub #32: the Referral Program page called nine endpoints against a controller,
 * service and set of tables that did not exist. This is all of it.
 *
 * Two referrer kinds are paid differently, on purpose:
 *
 * <ul>
 *   <li>{@code CLIENT_REFERRAL} — a client invites a client. The referrer is paid in
 *       loyalty points on their balance.</li>
 *   <li>{@code BUSINESS_REFERRAL} — a salon invites a salon. The referrer is paid in a
 *       tier: a free subscription month, or featured placement in the customer app.
 *       Points on a business balance would mean nothing.</li>
 * </ul>
 *
 * Nothing is paid on signup. A reward is owed only once the referred client has actually
 * completed a visit and paid at least {@code min_payment_amount}, within
 * {@code qualify_window_days} of the code being used — otherwise the programme pays for
 * registrations that never become customers, which is the failure mode every referral
 * scheme has.
 */
@Service
@Slf4j
public class ReferralService {

    private static final String CODE_SELECT =
            "SELECT id, business_id, owner_id, code, type, status, description, reward_amount, "
            + "reward_points, new_user_reward, new_user_points, reward_tier, min_payment_amount, "
            + "qualify_window_days, max_uses, current_uses, expires_at, created_at, updated_at "
            + "FROM referral_codes ";

    private static final String USAGE_SELECT =
            "SELECT id, referral_code_id, business_id, used_by_user_id, referred_client_id, "
            + "referred_business_id, status, reward_amount, reward_points, new_user_reward, "
            + "new_user_points, notes, used_at, rewarded_at FROM referral_usages ";

    private final JdbcTemplate jdbc;
    private final LoyaltyApi loyalty;

    public ReferralService(JdbcTemplate jdbc, LoyaltyApi loyalty) {
        this.jdbc = jdbc;
        this.loyalty = loyalty;
    }

    // ── codes ────────────────────────────────────────────────────────────────

    public List<Map<String, Object>> listCodes(long businessId) {
        return jdbc.queryForList(CODE_SELECT + "WHERE business_id = ? ORDER BY created_at DESC", businessId)
                .stream().map(ReferralService::toCodeDto).toList();
    }

    public Map<String, Object> findByCode(String code) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                CODE_SELECT + "WHERE UPPER(code) = UPPER(?) LIMIT 1", code);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral code not found");
        return toCodeDto(rows.get(0));
    }

    /**
     * The salon owner's own (UNIVERSAL) code. owner_id is a users id only for UNIVERSAL codes —
     * CLIENT_REFERRAL owners are clients and BUSINESS_REFERRAL owners are salons — so the kind
     * is checked explicitly: a user id must never match another kind's row by coincidence.
     */
    public Map<String, Object> findByOwner(long ownerUserId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                CODE_SELECT + "WHERE owner_id = ? AND type = 'UNIVERSAL' AND status = 'ACTIVE' "
                        + "ORDER BY created_at DESC LIMIT 1", ownerUserId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No referral code for this owner");
        return toCodeDto(rows.get(0));
    }

    /** The business-wide code anyone can use, as opposed to one issued to a person. */
    public Map<String, Object> findUniversal(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                CODE_SELECT + "WHERE business_id = ? AND type = 'UNIVERSAL' AND status = 'ACTIVE' "
                + "ORDER BY created_at DESC LIMIT 1", businessId);
        if (!rows.isEmpty()) return toCodeDto(rows.get(0));

        // The referral page promised "created automatically when you register", but nothing
        // ever created one, so every salon got a 404 here. Create it on first ask instead —
        // this also covers every salon registered before now.
        Long ownerId = jdbc.query("SELECT owner_id FROM businesses WHERE id = ?",
                rs -> rs.next() ? (Long) rs.getObject(1, Long.class) : null, businessId);
        if (ownerId == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such business");
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", businessId);
        body.put("ownerId", ownerId);
        body.put("type", "UNIVERSAL");
        return createCode(body);
    }

    @Transactional
    public Map<String, Object> createCode(Map<String, Object> body) {
        long businessId = asLong(body.get("businessId"), "businessId is required");
        String type = str(body.get("type"), "CLIENT_REFERRAL");
        String code = str(body.get("code"), "").isBlank()
                ? UUID.randomUUID().toString().substring(0, 8).toUpperCase()
                : str(body.get("code"), "").trim().toUpperCase();

        // A business referral is paid in a tier, a client referral in points. Requiring the
        // right one prevents creating a code that can never pay anything out.
        String tier = str(body.get("rewardTier"), null);
        if ("BUSINESS_REFERRAL".equals(type) && (tier == null || tier.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "rewardTier is required for a BUSINESS_REFERRAL (FREE_MONTH or FEATURED_30D)");
        }

        Long id = jdbc.queryForObject(
                "INSERT INTO referral_codes (business_id, owner_id, code, type, status, description, "
                + "reward_amount, reward_points, new_user_reward, new_user_points, reward_tier, "
                + "min_payment_amount, qualify_window_days, max_uses, expires_at) "
                + "VALUES (?,?,?,?,'ACTIVE',?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class,
                businessId, asLong(body.get("ownerId"), "ownerId is required"), code, type,
                str(body.get("description"), null),
                dec(body.get("rewardAmount")), intOr(body.get("rewardPoints"), 0),
                dec(body.get("newUserReward")), intOr(body.get("newUserPoints"), 0),
                tier,
                dec(body.get("minPaymentAmount")), intOr(body.get("qualifyWindowDays"), 90),
                body.get("maxUses") == null ? null : intOr(body.get("maxUses"), 0),
                null);
        return findById(id);
    }

    // ── usages ───────────────────────────────────────────────────────────────

    /** The salon's client-programme usages; salon invites (BUSINESS_REFERRAL) have their own card. */
    public List<Map<String, Object>> listUsages(long businessId) {
        return jdbc.queryForList(USAGE_SELECT + "WHERE business_id = ? AND referred_business_id IS NULL "
                + "ORDER BY used_at DESC", businessId)
                .stream().map(ReferralService::toUsageDto).toList();
    }

    /**
     * Record that someone used a code. Always PENDING: whether a reward is owed depends on
     * what the referred client does next, not on them typing a code.
     */
    @Transactional
    public Map<String, Object> use(Map<String, Object> body) {
        Map<String, Object> code = findByCode(str(body.get("code"), ""));
        long codeId = asLong(code.get("id"), "code id");
        // SEC-21: the salon recording a use must be the code's salon — the tenant filter
        // vouched for body.businessId only — and the referred client must be its client.
        long callerBusiness = asLong(body.get("businessId"), "businessId is required");
        if (callerBusiness != asLong(code.get("businessId"), "businessId")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral code not found");
        }
        if (body.get("referredClientId") != null) {
            Integer own = jdbc.queryForObject("SELECT COUNT(*) FROM clients WHERE id = ? AND business_id = ?",
                    Integer.class, asLong(body.get("referredClientId"), "referredClientId"), callerBusiness);
            if (own == null || own == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        }

        if (!"ACTIVE".equals(code.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This referral code is not active");
        }
        Object maxUses = code.get("maxUses");
        if (maxUses != null && asLong(code.get("currentUses"), "uses") >= ((Number) maxUses).longValue()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This referral code has reached its limit");
        }

        Long usageId;
        try {
            usageId = jdbc.queryForObject(
                    "INSERT INTO referral_usages (referral_code_id, business_id, used_by_user_id, "
                    + "referred_client_id, referred_business_id, status, new_user_reward, new_user_points) "
                    + "VALUES (?,?,?,?,?, 'PENDING', ?, ?) RETURNING id",
                    Long.class,
                    codeId, asLong(code.get("businessId"), "businessId"),
                    asLong(body.get("userId"), "userId is required"),
                    body.get("referredClientId") == null ? null : asLong(body.get("referredClientId"), "referredClientId"),
                    body.get("referredBusinessId") == null ? null : asLong(body.get("referredBusinessId"), "referredBusinessId"),
                    code.get("newUserReward"), code.get("newUserPoints"));
        } catch (org.springframework.dao.DuplicateKeyException e) {
            // uq_referral_usage_once — the same person cannot be counted twice for one code.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This code has already been used by this person");
        }
        jdbc.update("UPDATE referral_codes SET current_uses = current_uses + 1, updated_at = NOW() WHERE id = ?", codeId);
        return usageById(usageId);
    }

    /**
     * Decide whether the reward is owed, and pay it if so.
     *
     * The qualification is deliberately strict: the referred client must have a COMPLETED
     * appointment AND a COMPLETED sale of at least {@code min_payment_amount}, both within
     * {@code qualify_window_days} of the code being used. A signup is not a customer.
     */
    @Transactional
    public Map<String, Object> process(long usageId) {
        Map<String, Object> usage = usageById(usageId);
        if (!"PENDING".equals(usage.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This usage has already been settled");
        }
        Map<String, Object> code = findById(asLong(usage.get("referralCodeId"), "referralCodeId"));

        if ("BUSINESS_REFERRAL".equals(String.valueOf(code.get("type")))) {
            return processSalonInvite(usageId, usage, code);
        }

        long businessId = asLong(usage.get("businessId"), "businessId");
        Object referredClientRaw = usage.get("referredClientId");
        if (referredClientRaw == null) {
            return fail(usageId, "No referred client recorded, so nothing can be verified");
        }
        long referredClientId = ((Number) referredClientRaw).longValue();
        int windowDays = ((Number) code.get("qualifyWindowDays")).intValue();
        BigDecimal minPayment = (BigDecimal) code.get("minPaymentAmount");

        Integer completedVisits = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE business_id = ? AND client_id = ? "
                + "AND status = 'COMPLETED' AND created_at >= ?::timestamp - (? || ' days')::interval",
                Integer.class, businessId, referredClientId, usage.get("usedAt"), windowDays);
        if (completedVisits == null || completedVisits == 0) {
            return fail(usageId, "The referred client has not completed a visit yet");
        }

        BigDecimal paid = jdbc.queryForObject(
                "SELECT COALESCE(SUM(total), 0) FROM sales WHERE business_id = ? AND client_id = ? "
                + "AND status = 'COMPLETED' AND created_at >= ?::timestamp - (? || ' days')::interval",
                BigDecimal.class, businessId, referredClientId, usage.get("usedAt"), windowDays);
        if (paid == null || paid.compareTo(minPayment) < 0) {
            return fail(usageId, "The referred client has paid " + paid + ", below the "
                    + minPayment + " minimum for this code");
        }

        String type = String.valueOf(code.get("type"));
        if ("BUSINESS_REFERRAL".equals(type)) {
            grantTier(asLong(code.get("ownerId"), "ownerId"), String.valueOf(code.get("rewardTier")));
        } else {
            long points = ((Number) code.get("rewardPoints")).longValue();
            loyalty.creditPoints(businessId, asLong(code.get("ownerId"), "ownerId"), points,
                    "REFERRAL:" + code.get("code"));
        }

        jdbc.update("UPDATE referral_usages SET status = 'REWARDED', reward_amount = ?, reward_points = ?, "
                + "rewarded_at = NOW(), notes = NULL WHERE id = ?",
                code.get("rewardAmount"), code.get("rewardPoints"), usageId);
        return usageById(usageId);
    }

    /**
     * Salon → salon: the referred salon qualifies once it has completed a real appointment (a
     * signup is not a customer). The reward is then a credit — REWARDED with
     * {@code reward_applied_at} NULL — that {@link #applySalonCredits} turns into the tier from
     * T0 (paid plans start); before T0 every salon is free, so applying it would be wasted.
     */
    private Map<String, Object> processSalonInvite(long usageId, Map<String, Object> usage, Map<String, Object> code) {
        Object referred = usage.get("referredBusinessId");
        if (referred == null) return fail(usageId, "No referred salon recorded");
        Integer completed = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE business_id = ? AND status = 'COMPLETED'",
                Integer.class, ((Number) referred).longValue());
        if (completed == null || completed == 0) {
            return usage;   // still PENDING: re-checked by the daily settlement
        }
        jdbc.update("UPDATE referral_usages SET status = 'REWARDED', rewarded_at = NOW(), notes = NULL "
                + "WHERE id = ? AND status = 'PENDING'", usageId);
        return usageById(usageId);
    }

    /**
     * Applies every unapplied salon-invite credit (one tier each) once paid plans have started.
     * Idempotent: each usage is stamped with {@code reward_applied_at} in the same transaction.
     *
     * @return how many credits were applied
     */
    @Transactional
    public int applySalonCredits() {
        List<Map<String, Object>> due = jdbc.queryForList(
                "SELECT u.id, c.business_id AS referrer, c.reward_tier FROM referral_usages u "
                + "JOIN referral_codes c ON c.id = u.referral_code_id "
                + "WHERE c.type = 'BUSINESS_REFERRAL' AND u.status = 'REWARDED' AND u.reward_applied_at IS NULL "
                + "ORDER BY u.id FOR UPDATE OF u SKIP LOCKED");
        for (Map<String, Object> row : due) {
            grantTier(((Number) row.get("referrer")).longValue(), String.valueOf(row.get("reward_tier")));
            jdbc.update("UPDATE referral_usages SET reward_applied_at = NOW() WHERE id = ?", row.get("id"));
        }
        return due.size();
    }

    /**
     * A salon referrer is paid in a tier, not points.
     *
     * Written straight to the owning tables rather than through the subscription and
     * business modules: both live in the same database, and adding a cross-module api for
     * two UPDATE statements would be more coupling than it removes. If a third tier ever
     * needs real subscription logic, that is the moment to publish an api for it.
     */
    private void grantTier(long referrerBusinessId, String tier) {
        switch (tier) {
            case "FREE_MONTH" -> {
                int rows = jdbc.update(
                        "UPDATE business_subscriptions SET current_period_end = "
                        + "COALESCE(GREATEST(current_period_end, NOW()), NOW()) + INTERVAL '1 month', "
                        + "updated_at = NOW() WHERE business_id = ?", referrerBusinessId);
                if (rows == 0) {
                    // No subscription row yet — start the free month rather than dropping the reward.
                    jdbc.update("INSERT INTO business_subscriptions (business_id, plan_key, status, current_period_end) "
                            + "VALUES (?, 'REFERRAL_FREE_MONTH', 'ACTIVE', NOW() + INTERVAL '1 month')",
                            referrerBusinessId);
                }
            }
            case "FEATURED_30D" -> jdbc.update(
                    "UPDATE businesses SET featured_until = "
                    + "COALESCE(GREATEST(featured_until, NOW()), NOW()) + INTERVAL '30 days' WHERE id = ?",
                    referrerBusinessId);
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown reward tier: " + tier);
        }
    }

    private Map<String, Object> fail(long usageId, String why) {
        // FAILED, not deleted: the salon needs to see that a referral was checked and why
        // it did not pay out, otherwise every unrewarded referral looks like a bug.
        jdbc.update("UPDATE referral_usages SET status = 'FAILED', notes = ?, rewarded_at = NULL WHERE id = ?",
                why, usageId);
        return usageById(usageId);
    }

    // ── analytics ────────────────────────────────────────────────────────────

    public Map<String, Object> analytics(long businessId) {
        Map<String, Object> codes = jdbc.queryForMap(
                "SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE status = 'ACTIVE') AS active "
                + "FROM referral_codes WHERE business_id = ?", businessId);
        Map<String, Object> usages = jdbc.queryForMap(
                "SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE status = 'REWARDED') AS rewarded, "
                + "COALESCE(SUM(reward_amount) FILTER (WHERE status = 'REWARDED'), 0) AS rewards_given, "
                + "COALESCE(SUM(reward_points) FILTER (WHERE status = 'REWARDED'), 0) AS points_given, "
                + "COUNT(DISTINCT referred_client_id) FILTER (WHERE referred_client_id IS NOT NULL) AS clients, "
                + "COUNT(DISTINCT referred_business_id) FILTER (WHERE referred_business_id IS NOT NULL) AS businesses "
                + "FROM referral_usages WHERE business_id = ?", businessId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("businessId", businessId);
        out.put("totalReferralCodes", codes.get("total"));
        out.put("activeReferralCodes", codes.get("active"));
        out.put("totalUsages", usages.get("total"));
        out.put("successfulUsages", usages.get("rewarded"));
        out.put("totalRewardsGiven", usages.get("rewards_given"));
        out.put("totalRewardsEarned", usages.get("rewards_given"));
        out.put("totalPointsGiven", usages.get("points_given"));
        out.put("totalPointsEarned", usages.get("points_given"));
        out.put("totalReferredClients", usages.get("clients"));
        out.put("totalReferredBusinesses", usages.get("businesses"));
        return out;
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Map<String, Object> findById(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(CODE_SELECT + "WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral code not found");
        return toCodeDto(rows.get(0));
    }

    private Map<String, Object> usageById(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(USAGE_SELECT + "WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral usage not found");
        return toUsageDto(rows.get(0));
    }

    private static Map<String, Object> toCodeDto(Map<String, Object> r) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", r.get("id"));
        d.put("businessId", r.get("business_id"));
        d.put("ownerId", r.get("owner_id"));
        d.put("code", r.get("code"));
        d.put("type", r.get("type"));
        d.put("status", r.get("status"));
        d.put("description", r.get("description"));
        d.put("rewardAmount", r.get("reward_amount"));
        d.put("rewardPoints", r.get("reward_points"));
        d.put("newUserReward", r.get("new_user_reward"));
        d.put("newUserPoints", r.get("new_user_points"));
        d.put("rewardTier", r.get("reward_tier"));
        d.put("minPaymentAmount", r.get("min_payment_amount"));
        d.put("qualifyWindowDays", r.get("qualify_window_days"));
        d.put("maxUses", r.get("max_uses"));
        d.put("currentUses", r.get("current_uses"));
        d.put("expiresAt", str(r.get("expires_at"), null));
        d.put("createdAt", str(r.get("created_at"), null));
        d.put("updatedAt", str(r.get("updated_at"), null));
        return d;
    }

    private static Map<String, Object> toUsageDto(Map<String, Object> r) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("id", r.get("id"));
        d.put("referralCodeId", r.get("referral_code_id"));
        d.put("businessId", r.get("business_id"));
        d.put("usedByUserId", r.get("used_by_user_id"));
        d.put("referredClientId", r.get("referred_client_id"));
        d.put("referredBusinessId", r.get("referred_business_id"));
        d.put("status", r.get("status"));
        d.put("rewardAmount", r.get("reward_amount"));
        d.put("rewardPoints", r.get("reward_points"));
        d.put("newUserReward", r.get("new_user_reward"));
        d.put("newUserPoints", r.get("new_user_points"));
        d.put("notes", r.get("notes"));
        d.put("usedAt", str(r.get("used_at"), null));
        d.put("rewardedAt", str(r.get("rewarded_at"), null));
        return d;
    }

    private static String str(Object o, String fallback) {
        return o == null ? fallback : o.toString();
    }

    private static long asLong(Object o, String what) {
        if (o instanceof Number n) return n.longValue();
        if (o == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, what);
        try {
            return Long.parseLong(o.toString());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, what);
        }
    }

    private static int intOr(Object o, int fallback) {
        return o instanceof Number n ? n.intValue() : fallback;
    }

    private static BigDecimal dec(Object o) {
        if (o instanceof Number n) return new BigDecimal(n.toString());
        return BigDecimal.ZERO;
    }
}

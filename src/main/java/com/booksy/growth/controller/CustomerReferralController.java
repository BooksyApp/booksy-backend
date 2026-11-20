package com.booksy.growth.controller;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.growth.service.ReferralService;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * customer-app: the referral programme from the side of the person doing the referring.
 *
 * #32 built the whole programme for the manager app — a salon could create codes, watch
 * analytics and settle usages. The client, who is the one with friends to invite, had no
 * route to any of it: /api/referrals is the salon's surface. So a feature whose entire
 * premise is "a customer invites someone" was unreachable by customers.
 *
 * A client code is per salon, because the reward terms are the salon's. This exposes the
 * caller's code for a salon (minting one on first ask from that salon's UNIVERSAL
 * template), the codes they already hold, and a way to redeem someone else's.
 */
@RestController
@RequestMapping("/api/customer/referral")
@RequiredArgsConstructor
public class CustomerReferralController {

    private final ReferralService referrals;
    private final JdbcTemplate jdbc;

    /** Every code this customer holds, across the salons they have visited. */
    @GrowthIdsOut.Out(PublicIdKind.REFERRAL_CODE)
    @GetMapping
    public List<Map<String, Object>> myCodes(Authentication auth) {
        String email = requireEmail(auth);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Long clientId : clientIds(email)) {
            for (Map<String, Object> row : jdbc.queryForList(
                    "SELECT rc.id, rc.business_id, rc.code, rc.reward_points, rc.new_user_points, "
                    + "rc.current_uses, b.name AS business_name "
                    + "FROM referral_codes rc JOIN businesses b ON b.id = rc.business_id "
                    + "WHERE rc.owner_id = ? AND rc.type = 'CLIENT_REFERRAL' AND rc.status = 'ACTIVE'",
                    clientId)) {
                out.add(present(row, clientId));
            }
        }
        return out;
    }

    /**
     * This customer's code for one salon, minted on first ask. The terms are copied from
     * the salon's UNIVERSAL code — that is the salon saying what a referral is worth. A
     * salon that runs no referral programme has none, and the honest answer is that there
     * is nothing to share rather than a code that can never pay out.
     */
    @GrowthIdsOut.Out(PublicIdKind.REFERRAL_CODE)
    @GetMapping("/my-code")
    public Map<String, Object> myCode(Authentication auth, @RequestParam long businessId) {
        String email = requireEmail(auth);
        Long clientId = clientIdFor(email, businessId);
        if (clientId == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "You have no client record at this salon yet. Book a visit first.");
        }

        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT rc.id, rc.business_id, rc.code, rc.reward_points, rc.new_user_points, "
                + "rc.current_uses, b.name AS business_name "
                + "FROM referral_codes rc JOIN businesses b ON b.id = rc.business_id "
                + "WHERE rc.owner_id = ? AND rc.business_id = ? AND rc.type = 'CLIENT_REFERRAL' "
                + "AND rc.status = 'ACTIVE' LIMIT 1",
                clientId, businessId);
        if (!existing.isEmpty()) return present(existing.get(0), clientId);

        Map<String, Object> template;
        try {
            template = referrals.findUniversal(businessId);
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "This salon does not run a referral programme yet.");
        }

        Map<String, Object> body = new HashMap<>();
        body.put("businessId", businessId);
        body.put("ownerId", clientId);
        body.put("type", "CLIENT_REFERRAL");
        body.put("rewardPoints", template.get("rewardPoints"));
        body.put("rewardAmount", template.get("rewardAmount"));
        body.put("newUserPoints", template.get("newUserPoints"));
        body.put("newUserReward", template.get("newUserReward"));
        body.put("minPaymentAmount", template.get("minPaymentAmount"));
        body.put("qualifyWindowDays", template.get("qualifyWindowDays"));
        body.put("description", "Invite a friend");
        Map<String, Object> created = referrals.createCode(body);

        Map<String, Object> shaped = new LinkedHashMap<>(created);
        shaped.put("businessName", businessNameOf(businessId));
        shaped.put("pendingCount", 0);
        shaped.put("rewardedCount", 0);
        return shaped;
    }

    /** Redeem someone else's code. The reward is settled later, once this visit is paid for. */
    @GrowthIdsOut.Out(PublicIdKind.REFERRAL_USAGE)
    @PostMapping("/redeem")
    public Map<String, Object> redeem(Authentication auth, @RequestBody Map<String, Object> body) {
        String email = requireEmail(auth);
        Object code = body.get("code");
        if (code == null || String.valueOf(code).isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "code is required");
        }
        Map<String, Object> referralCode = referrals.findByCode(String.valueOf(code).trim().toUpperCase());
        long businessId = ((Number) referralCode.get("businessId")).longValue();

        Long clientId = clientIdFor(email, businessId);
        if (clientId == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Book a visit at this salon first, then redeem the code.");
        }
        Long userId = userIdFor(email);
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Account not found");
        }
        // A CLIENT_REFERRAL code's owner_id is the owning client: nobody refers themselves.
        Object owner = referralCode.get("ownerId");
        if ("CLIENT_REFERRAL".equals(referralCode.get("type")) && owner instanceof Number n
                && n.longValue() == clientId) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You cannot use your own referral code.");
        }

        Map<String, Object> use = new HashMap<>();
        use.put("code", referralCode.get("code"));
        // SEC-21 made ReferralService.use() demand the caller's businessId; this path builds the
        // map itself and never set it, so every customer redeem answered 400 "businessId is required".
        use.put("businessId", businessId);
        use.put("userId", userId);
        use.put("referredClientId", clientId);
        return referrals.use(use);
    }

    /** A code plus how it is doing — a bare code tells the referrer nothing. */
    private Map<String, Object> present(Map<String, Object> row, long clientId) {
        Map<String, Object> out = new LinkedHashMap<>();
        long codeId = ((Number) row.get("id")).longValue();
        out.put("id", codeId);
        out.put("businessId", row.get("business_id"));
        out.put("businessName", row.get("business_name"));
        out.put("code", row.get("code"));
        out.put("rewardPoints", row.get("reward_points"));
        out.put("newUserPoints", row.get("new_user_points"));
        out.put("uses", row.get("current_uses"));
        out.put("pendingCount", countUsages(codeId, "PENDING"));
        out.put("rewardedCount", countUsages(codeId, "REWARDED"));
        out.put("ownerClientId", clientId);
        return out;
    }

    private int countUsages(long codeId, String status) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM referral_usages WHERE referral_code_id = ? AND status = ?",
                Integer.class, codeId, status);
        return n == null ? 0 : n;
    }

    private List<Long> clientIds(String email) {
        return jdbc.queryForList(
                "SELECT id FROM clients WHERE LOWER(email) = LOWER(?) AND status NOT IN ('DELETED','ERASED')",
                Long.class, email);
    }

    private Long clientIdFor(String email, long businessId) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM clients WHERE LOWER(email) = LOWER(?) AND business_id = ? "
                + "AND status NOT IN ('DELETED','ERASED') LIMIT 1",
                Long.class, email, businessId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private Long userIdFor(String email) {
        List<Long> ids = jdbc.queryForList(
                "SELECT id FROM users WHERE LOWER(email) = LOWER(?) LIMIT 1", Long.class, email);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private String businessNameOf(long businessId) {
        List<String> names = jdbc.queryForList(
                "SELECT name FROM businesses WHERE id = ?", String.class, businessId);
        return names.isEmpty() ? null : names.get(0);
    }

    private static String requireEmail(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }
}

package com.booksy.growth.controller;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The salon's loyalty rules: points per unit spent, and the stamp card.
 *
 * They lived as columns on businesses with no endpoint, so a salon could not turn either
 * on — the points programme only worked if someone edited the database, and the stamp card
 * had no way to be configured at all.
 *
 * Under /api/businesses/{businessId} so the tenant filter checks ownership.
 */
@RestController
@RequiredArgsConstructor
public class LoyaltySettingsController {

    /** Admin switches (feature_flags): switched off = 403 FEATURE_DISABLED; the clients hide the feature. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final JdbcTemplate jdbc;
    private final com.booksy.growth.service.LoyaltyService loyalty;
    private final com.booksy.platform.ids.api.PublicIds publicIds;

    @GetMapping("/api/businesses/{businessId}/loyalty-settings")
    public Map<String, Object> get(@PathVariable long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT loyalty_points_per_unit, loyalty_visits_for_reward, loyalty_reward_service_id "
                + "FROM businesses WHERE id = ?", businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> row = rows.isEmpty() ? Map.of() : rows.get(0);
        out.put("pointsPerUnit", row.get("loyalty_points_per_unit"));
        out.put("visitsForReward", row.get("loyalty_visits_for_reward"));
        out.put("rewardServiceId", row.get("loyalty_reward_service_id"));
        return out;
    }

    /**
     * Null clears a rule rather than zeroing it: "no stamp card" and "a stamp card that
     * needs zero visits" are different, and only one of them is a setting.
     */
    @PutMapping("/api/businesses/{businessId}/loyalty-settings")
    public Map<String, Object> update(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        if (body.containsKey("pointsPerUnit")) {
            jdbc.update("UPDATE businesses SET loyalty_points_per_unit = ? WHERE id = ?",
                    decOrNull(body.get("pointsPerUnit")), businessId);
        }
        if (body.containsKey("visitsForReward")) {
            jdbc.update("UPDATE businesses SET loyalty_visits_for_reward = ? WHERE id = ?",
                    intOrNull(body.get("visitsForReward")), businessId);
        }
        if (body.containsKey("rewardServiceId")) {
            jdbc.update("UPDATE businesses SET loyalty_reward_service_id = ? WHERE id = ?",
                    GrowthIdsOut.in(publicIds, PublicIdKind.SERVICE, body.get("rewardServiceId"), businessId), businessId);
        }
        return get(businessId);
    }

    private static BigDecimal decOrNull(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        try {
            return new BigDecimal(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer intOrNull(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        try {
            int v = Integer.parseInt(String.valueOf(o).trim());
            return v <= 0 ? null : v;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long longOrNull(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        try {
            return Long.parseLong(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Who is on the salon's loyalty card, and where each of them has got to.
     *
     * The stamp card was a number in a settings box and nothing else: there was no way to
     * see who was collecting, how many stamps they had, or to put a client on it. A
     * loyalty scheme nobody can look at is a scheme nobody runs.
     */
    @GetMapping("/api/businesses/{businessId}/loyalty-card/clients")
    public List<Map<String, Object>> cardHolders(@PathVariable long businessId) {
        requireFeature("loyalty_cards", businessId);
        return jdbc.queryForList(
                "SELECT la.client_id, la.visits_count, la.rewards_available, la.rewards_used, "
                + "la.points_balance, TRIM(CONCAT(c.first_name, ' ', COALESCE(c.last_name, ''))) AS client_name, "
                + "c.email, c.phone "
                + "FROM loyalty_accounts la JOIN clients c ON c.id = la.client_id "
                + "WHERE la.business_id = ? AND c.status NOT IN ('DELETED','ERASED') "
                + "ORDER BY la.rewards_available DESC, la.visits_count DESC",
                businessId);
    }

    /** Puts a client on the card. Idempotent: an existing holder is left as they are. */
    @PostMapping("/api/businesses/{businessId}/loyalty-card/clients/{clientId}")
    public Map<String, Object> addHolder(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        requireFeature("loyalty_cards", businessId);
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM loyalty_accounts WHERE business_id = ? AND client_id = ?",
                Integer.class, businessId, clientId);
        if (exists == null || exists == 0) {
            jdbc.update("INSERT INTO loyalty_accounts (business_id, client_id, points_balance) VALUES (?, ?, 0)",
                    businessId, clientId);
        }
        return Map.of("clientId", clientId, "added", true);
    }

    /**
     * A stamp added or removed by hand — a visit taken on paper, or one added in error.
     * The reward is granted the moment the card is full, exactly as a paid visit does it.
     */
    @PostMapping("/api/businesses/{businessId}/loyalty-card/clients/{clientId}/stamp")
    public Map<String, Object> stamp(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                     @RequestBody(required = false) Map<String, Object> body) {
        requireFeature("loyalty_cards", businessId);
        int delta = body == null || body.get("delta") == null ? 1
                : Integer.parseInt(String.valueOf(body.get("delta")).trim());
        if (delta > 0) {
            for (int i = 0; i < delta; i++) loyalty.recordVisit(businessId, clientId);
        } else if (delta < 0) {
            jdbc.update("UPDATE loyalty_accounts SET visits_count = GREATEST(0, visits_count + ?) "
                    + "WHERE business_id = ? AND client_id = ?", delta, businessId, clientId);
        }
        return loyalty.visitReward(businessId, clientId);
    }

    /** FG-W4-07: the salon's levels, by the lifetime points a client has earned there. */
    @GetMapping("/api/businesses/{businessId}/loyalty-tiers")
    public List<Map<String, Object>> tiers(@PathVariable long businessId) {
        return loyalty.tiers(businessId);
    }

    @PutMapping("/api/businesses/{businessId}/loyalty-tiers")
    public List<Map<String, Object>> setTiers(@PathVariable long businessId, @RequestBody List<Map<String, Object>> body) {
        return loyalty.replaceTiers(businessId, body);
    }
}

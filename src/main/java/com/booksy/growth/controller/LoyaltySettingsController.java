package com.booksy.growth.controller;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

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

    private final JdbcTemplate jdbc;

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
                    longOrNull(body.get("rewardServiceId")), businessId);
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
}

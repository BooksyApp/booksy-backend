package com.booksy.growth.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.LoyaltyService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Everything the till needs to know about one client before it can price a bill: what
 * their membership covers, how many package sessions they have, whether they have earned
 * a free service, and their points balance.
 *
 * One call, because the alternative is the checkout screen making four and showing the
 * cashier a payment method that turns out to be unusable after they pick it.
 */
@RestController
@RequiredArgsConstructor
public class TillBenefitsController {

    /** Admin switches (feature_flags): switched off = 403 FEATURE_DISABLED; the clients hide the feature. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private boolean off(String key, long businessId) {
        return com.booksy.platform.features.FeatureGate.off(features, key, businessId);
    }


    private final JdbcTemplate jdbc;
    private final LoyaltyService loyalty;

    @GrowthIdsOut.Out(nested = {"memberships=CLIENT_MEMBERSHIP", "packages=CLIENT_PACKAGE", "giftCards=GIFT_CARD"})
    @GetMapping("/api/businesses/{businessId}/clients/{clientId}/benefits")
    public Map<String, Object> benefits(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("points", loyalty.balance(businessId, clientId));
        out.putAll(loyalty.visitReward(businessId, clientId));
        // Free services earned on the loyalty cards (the current scheme) as well as the old
        // business-wide stamp count. Only the old one was reported, so a client who had
        // filled a card showed "0 rewards" at the till and could not use what they had
        // earned — even though spending one (consumeVisitReward) already took cards first.
        Integer cardRewards = off("loyalty_cards", businessId) ? Integer.valueOf(0) : jdbc.queryForObject(
                "SELECT COALESCE(SUM(clc.rewards_available), 0) FROM client_loyalty_cards clc "
                + "JOIN loyalty_cards lc ON lc.id = clc.card_id "
                + "WHERE clc.client_id = ? AND lc.business_id = ? AND lc.active",
                Integer.class, clientId, businessId);
        Object legacy = out.get("rewardsAvailable");
        int legacyRewards = legacy instanceof Number n ? n.intValue() : 0;
        out.put("rewardsAvailable", legacyRewards + (cardRewards == null ? 0 : cardRewards));

        // Memberships, with the services each one covers, so the screen can grey out a
        // line the plan does not include instead of failing at confirm.
        List<Map<String, Object>> memberships = jdbc.queryForList(
                "SELECT cm.id, cm.sessions_remaining, cm.renews_at, cm.frozen_until, m.id AS membership_id, m.name, "
                + "m.discount_percent, m.included_sessions "
                + "FROM client_memberships cm JOIN memberships m ON m.id = cm.membership_id "
                + "WHERE cm.client_id = ? AND m.business_id = ? AND cm.status <> 'EXPIRED' "
                + "AND cm.renews_at > now()",
                clientId, businessId);
        for (Map<String, Object> m : memberships) {
            m.put("serviceIds", jdbc.queryForList(
                    "SELECT service_id FROM membership_services WHERE membership_id = ?",
                    Long.class, ((Number) m.get("membership_id")).longValue()));
        }
        out.put("memberships", off("memberships", businessId) ? List.of() : memberships);

        out.put("packages", off("packages", businessId) ? List.of() : jdbc.queryForList(
                "SELECT cp.id, cp.sessions_remaining, sp.name, sp.service_id "
                + "FROM client_packages cp JOIN service_packages sp ON sp.id = cp.package_id "
                + "WHERE cp.client_id = ? AND sp.business_id = ? AND cp.sessions_remaining > 0 "
                + "AND (cp.expires_at IS NULL OR cp.expires_at > now())",
                clientId, businessId));

        out.put("giftCards", off("gift_cards", businessId) ? List.of() : jdbc.queryForList(
                "SELECT code, balance FROM gift_cards WHERE business_id = ? AND status = 'ACTIVE' "
                + "AND balance > 0 AND LOWER(issued_to_email) = "
                + "(SELECT LOWER(email) FROM clients WHERE id = ?)",
                businessId, clientId));
        return out;
    }
}

package com.booksy.growth.controller;


import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * customer-app #8: the things a customer owns, which the product held and never showed
 * them.
 *
 * Points accrue on every sale, a salon can sell a package or hand over a gift card, and
 * none of it was visible to the person it belonged to: /api/loyalty, /api/packages and
 * /api/gift-cards are the salon's surface and are keyed by a clientId the customer has no
 * way to know. Worse, a customer is a separate client row at every salon they visit, so
 * "how many points do I have" has no single answer to look up.
 *
 * One call returns all of it, resolved from the JWT email across every salon. Gift cards
 * are a lookup by code, not a list — a card is bearer value, there is no owner column to
 * query by, and inventing a list would mean claiming a link that does not exist.
 */
@RestController
@RequestMapping("/api/customer/wallet")
@RequiredArgsConstructor
public class CustomerWalletController {

    private final JdbcTemplate jdbc;
    private final com.booksy.growth.service.LoyaltyService loyalty;

    @GrowthIdsOut.Out(nested = {"packages=CLIENT_PACKAGE"})
    @GetMapping
    public Map<String, Object> wallet(Authentication auth) {
        String email = requireEmail(auth);

        List<Map<String, Object>> points = new ArrayList<>();
        List<Map<String, Object>> packages = new ArrayList<>();
        // FG-W6-06: wallet credit per salon (the W6-07 ledger: debt side adds, credit side takes away).
        List<Map<String, Object>> wallets = new ArrayList<>();
        int totalPoints = 0;

        for (Map<String, Object> client : clientRows(email)) {
            long clientId = ((Number) client.get("id")).longValue();
            long businessId = ((Number) client.get("business_id")).longValue();
            String businessName = (String) client.get("business_name");

            BigDecimal net = safeList("SELECT COALESCE(SUM(CASE WHEN kind IN ('DEBT','SPEND','TOPUP_REFUND') "
                    + "THEN amount ELSE -amount END), 0) AS net FROM client_balance_entries WHERE client_id = ?", clientId)
                    .stream().findFirst().map(r -> (BigDecimal) r.get("net")).orElse(BigDecimal.ZERO);
            if (net.signum() < 0) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("businessId", businessId);
                w.put("businessName", businessName);
                w.put("credit", net.negate());
                w.put("currency", client.get("currency"));
                wallets.add(w);
            }

            Integer balance = queryInt(
                    "SELECT points_balance FROM loyalty_accounts WHERE business_id = ? AND client_id = ?",
                    businessId, clientId);
            if (balance != null && balance > 0) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("businessId", businessId);
                row.put("businessName", businessName);
                row.put("points", balance);
                // UX-32: what the points are worth, in that salon's own currency.
                row.put("currency", client.get("currency"));
                row.put("worth", com.booksy.growth.service.LoyaltyService.worth(balance));
                // FG-W4-07: the level this client has reached at the salon.
                row.put("tier", loyalty.tier(businessId, clientId));
                points.add(row);
                totalPoints += balance;
            }

            for (Map<String, Object> p : safeList(
                    "SELECT cp.id, cp.sessions_remaining, cp.purchased_at, "
                    + "cp.expires_at, sp.name AS package_name, sp.sessions_total "
                    + "FROM client_packages cp JOIN service_packages sp ON sp.id = cp.package_id "
                    + "WHERE cp.client_id = ? AND cp.sessions_remaining > 0 "
                    + "ORDER BY cp.purchased_at DESC", clientId)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", p.get("id"));
                row.put("businessId", businessId);
                row.put("businessName", businessName);
                row.put("name", p.get("package_name"));
                row.put("sessionsRemaining", p.get("sessions_remaining"));
                row.put("sessionsTotal", p.get("sessions_total"));
                row.put("purchasedAt", str(p.get("purchased_at")));
                row.put("expiresAt", str(p.get("expires_at")));
                packages.add(row);
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalPoints", totalPoints);
        // UX-32: the redemption rate, so the apps can say "100 points = 1.00 off".
        out.put("pointsPerCurrencyUnit", com.booksy.growth.service.LoyaltyService.POINTS_PER_CURRENCY_UNIT);
        out.put("points", points);
        out.put("packages", packages);
        out.put("wallets", wallets);
        // gift_cards.issued_to_email exists, so a card handed to this customer can be
        // listed rather than only looked up by code. The lookup below still stands for a
        // card someone gave them that was issued to a different address.
        out.put("giftCards", safeList(
                "SELECT gc.code, gc.balance, gc.initial_amount, gc.status, gc.expires_at, gc.business_id, "
                + "b.name AS business_name, b.currency, b.cover_image_url AS salon_cover FROM gift_cards gc "
                + "LEFT JOIN businesses b ON b.id = gc.business_id "
                + "WHERE LOWER(gc.issued_to_email) = LOWER(?) AND gc.status = 'ACTIVE' "
                + "ORDER BY gc.created_at DESC", email).stream().map(CustomerWalletController::card).toList());
        return out;
    }

    private static Map<String, Object> card(Map<String, Object> r) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("code", r.get("code"));
        out.put("balance", r.get("balance") == null ? BigDecimal.ZERO : r.get("balance"));
        out.put("initialAmount", r.get("initial_amount"));
        out.put("status", r.get("status"));
        out.put("expiresAt", str(r.get("expires_at")));
        out.put("businessName", r.get("business_name"));
        out.put("salonCoverUrl", r.get("salon_cover"));
        // Which salon it is spent at — the booking screen offers only that salon's cards.
        out.put("businessId", r.get("business_id"));
        // A card is spent only at the salon that issued it, so it is worth that salon's money.
        out.put("currency", r.get("currency"));
        return out;
    }

    /** A gift card is bearer value: anyone holding the code may check its balance. */
    @GetMapping("/gift-card/{code}")
    public Map<String, Object> giftCard(Authentication auth, @PathVariable String code) {
        requireEmail(auth);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT gc.code, gc.initial_amount, gc.balance, gc.status, gc.expires_at, b.name AS business_name, b.cover_image_url AS salon_cover "
                + "FROM gift_cards gc LEFT JOIN businesses b ON b.id = gc.business_id WHERE gc.code = ?",
                code.trim().toUpperCase());
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No gift card with that code");
        }
        return card(rows.get(0));
    }

    private List<Map<String, Object>> clientRows(String email) {
        return jdbc.queryForList(
                "SELECT c.id, c.business_id, b.name AS business_name, b.currency FROM clients c "
                + "JOIN businesses b ON b.id = c.business_id "
                + "WHERE LOWER(c.email) = LOWER(?) AND c.status NOT IN ('DELETED','ERASED')",
                email);
    }

    private Integer queryInt(String sql, Object... args) {
        List<Integer> rows = jdbc.queryForList(sql, Integer.class, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Tables from later migrations may be missing on an older DB — an empty wallet section
     *  is a better answer than a 500 that hides the sections that did load. */
    private List<Map<String, Object>> safeList(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            return List.of();
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String requireEmail(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }

    /**
     * Claims a gift card by code.
     *
     * A card issued over the counter is written against whatever email the buyer gave, or
     * none at all — so the person actually holding it saw nothing in their wallet and had
     * to type the code at the till every time. Claiming attaches it to this account, which
     * is what makes it show up in Rewards and usable when booking.
     *
     * A card already claimed by someone else is refused: it is money, and two people must
     * not both believe they hold it.
     */
    @org.springframework.web.bind.annotation.PostMapping("/gift-card/claim")
    @org.springframework.transaction.annotation.Transactional
    public java.util.Map<String, Object> claimGiftCard(
            org.springframework.security.core.Authentication auth,
            @org.springframework.web.bind.annotation.RequestBody java.util.Map<String, Object> body) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        String email = auth.getName();
        Object raw = body.get("code");
        if (raw == null || String.valueOf(raw).isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "Enter the code on the card");
        }
        String code = String.valueOf(raw).trim().toUpperCase();

        java.util.List<java.util.Map<String, Object>> found = jdbc.queryForList(
                "SELECT gc.id, gc.balance, gc.status, gc.expires_at, gc.issued_to_email, "
                + "b.name AS business_name FROM gift_cards gc "
                + "LEFT JOIN businesses b ON b.id = gc.business_id WHERE UPPER(gc.code) = ?", code);
        if (found.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "No gift card with that code");
        }
        java.util.Map<String, Object> card = found.get(0);

        String owner = (String) card.get("issued_to_email");
        if (owner != null && !owner.isBlank() && !owner.equalsIgnoreCase(email)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT,
                    "This card is already in someone else's wallet");
        }
        if (!"ACTIVE".equalsIgnoreCase(String.valueOf(card.get("status")))) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "This card is no longer active");
        }

        jdbc.update("UPDATE gift_cards SET issued_to_email = ?, updated_at = now() WHERE id = ?",
                email, ((Number) card.get("id")).longValue());

        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("code", code);
        out.put("balance", card.get("balance"));
        out.put("businessName", card.get("business_name"));
        out.put("expiresAt", card.get("expires_at"));
        out.put("message", "Added to your wallet");
        return out;
    }
}

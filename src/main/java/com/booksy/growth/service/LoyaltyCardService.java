package com.booksy.growth.service;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Stamp cards: come N times before a date, one service is free.
 *
 * A card is a row rather than a setting because a salon runs several over a year, each
 * with its own name, reward and closing date — and wants to see the ones it has run.
 *
 * Everyone is put on a new card the moment it is created. A card a client has to be
 * enrolled in one by one is a card that never gets going.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LoyaltyCardService {

    private final JdbcTemplate jdbc;

    public List<Map<String, Object>> list(long businessId) {
        List<Map<String, Object>> cards = jdbc.queryForList(
                "SELECT lc.*, s.name AS reward_service_name, "
                + "(SELECT COUNT(*) FROM client_loyalty_cards c WHERE c.card_id = lc.id) AS holders, "
                + "(SELECT COALESCE(SUM(c.rewards_available), 0) FROM client_loyalty_cards c "
                + " WHERE c.card_id = lc.id) AS rewards_waiting, "
                + "(SELECT COALESCE(SUM(c.rewards_used), 0) FROM client_loyalty_cards c "
                + " WHERE c.card_id = lc.id) AS rewards_used "
                + "FROM loyalty_cards lc LEFT JOIN services s ON s.id = lc.reward_service_id "
                + "WHERE lc.business_id = ? ORDER BY lc.active DESC, lc.created_at DESC",
                businessId);
        for (Map<String, Object> card : cards) {
            Object validUntil = card.get("valid_until");
            card.put("expired", validUntil != null && LocalDate.parse(validUntil.toString()).isBefore(LocalDate.now()));
        }
        return cards;
    }

    /** The people holding one card, fullest first. */
    public List<Map<String, Object>> holders(long businessId, long cardId) {
        requireOwned(businessId, cardId);
        return jdbc.queryForList(
                "SELECT clc.id, clc.client_id, clc.stamps, clc.rewards_available, clc.rewards_used, "
                + "TRIM(CONCAT(c.first_name, ' ', COALESCE(c.last_name, ''))) AS client_name, "
                + "c.email, c.phone "
                + "FROM client_loyalty_cards clc JOIN clients c ON c.id = clc.client_id "
                + "WHERE clc.card_id = ? AND c.status NOT IN ('DELETED','ERASED') "
                + "ORDER BY clc.rewards_available DESC, clc.stamps DESC",
                cardId);
    }

    @Transactional
    public Map<String, Object> create(long businessId, Map<String, Object> body) {
        String name = body.get("name") == null ? "" : String.valueOf(body.get("name")).trim();
        int visits = intOr(body.get("visitsRequired"), 0);
        if (name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Give the card a name");
        }
        if (visits <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A card needs at least one visit");
        }
        Long id = jdbc.queryForObject(
                "INSERT INTO loyalty_cards (business_id, name, visits_required, reward_service_id, valid_until, "
                + "color_from, color_to, icon) VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class, businessId, name, visits,
                longOrNull(body.get("rewardServiceId")), dateOrNull(body.get("validUntil")),
                hex(body.get("colorFrom")), hex(body.get("colorTo")),
                body.get("icon") == null ? null : String.valueOf(body.get("icon")).trim());

        // Everyone on the books joins at once. Nobody hands out a stamp card by asking
        // each customer to opt in first.
        int joined = jdbc.update(
                "INSERT INTO client_loyalty_cards (card_id, client_id) "
                + "SELECT ?, id FROM clients WHERE business_id = ? AND status NOT IN ('DELETED','ERASED') "
                + "ON CONFLICT DO NOTHING",
                id, businessId);
        log.info("Loyalty card {} created for business {} and given to {} clients", id, businessId, joined);

        Map<String, Object> out = new LinkedHashMap<>(byId(businessId, id));
        out.put("assignedTo", joined);
        return out;
    }

    /** The card's look. Colours only — a free-text style would let a salon make its own
     *  card unreadable in an app it does not control. */
    @Transactional
    public Map<String, Object> restyle(long businessId, long cardId, Map<String, Object> body) {
        requireOwned(businessId, cardId);
        jdbc.update("UPDATE loyalty_cards SET color_from = ?, color_to = ?, icon = ? WHERE id = ?",
                hex(body.get("colorFrom")), hex(body.get("colorTo")),
                body.get("icon") == null ? null : String.valueOf(body.get("icon")).trim(), cardId);
        return byId(businessId, cardId);
    }

    /** Ends a card without deleting it: what people already earned stays earned. */
    @Transactional
    public void deactivate(long businessId, long cardId) {
        requireOwned(businessId, cardId);
        jdbc.update("UPDATE loyalty_cards SET active = false WHERE id = ?", cardId);
    }

    /**
     * The client must be this salon's. Only the card was checked, so a salon could put
     * another salon's client on its card — and then read their name and email in the
     * holders list.
     */
    private void requireClientOf(long businessId, long clientId) {
        Integer n = jdbc.queryForObject(
                "SELECT COUNT(*) FROM clients WHERE id = ? AND business_id = ?", Integer.class, clientId, businessId);
        if (n == null || n == 0) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "Client not found");
        }
    }

    /** Puts one client on a card they were not on — a new client, or one who was missed. */
    @Transactional
    public void addHolder(long businessId, long cardId, long clientId) {
        requireOwned(businessId, cardId);
        requireClientOf(businessId, clientId);
        jdbc.update("INSERT INTO client_loyalty_cards (card_id, client_id) VALUES (?, ?) "
                + "ON CONFLICT DO NOTHING", cardId, clientId);
    }

    /**
     * A stamp by hand — a visit taken on paper, or one added in error.
     *
     * The reward is granted the moment the card fills, the same way a paid visit does it.
     */
    @Transactional
    public Map<String, Object> stamp(long businessId, long cardId, long clientId, int delta) {
        requireOwned(businessId, cardId);
        requireClientOf(businessId, clientId);
        if (delta > 0) {
            addStamps(cardId, clientId, delta);
        } else if (delta < 0) {
            jdbc.update("UPDATE client_loyalty_cards SET stamps = GREATEST(0, stamps + ?) "
                    + "WHERE card_id = ? AND client_id = ?", delta, cardId, clientId);
        }
        try {
            return jdbc.queryForMap(
                    "SELECT stamps, rewards_available, rewards_used FROM client_loyalty_cards "
                    + "WHERE card_id = ? AND client_id = ?", cardId, clientId);
        } catch (Exception e) {
            return Map.of("stamps", 0, "rewards_available", 0, "rewards_used", 0);
        }
    }

    /**
     * A paid visit stamps every live card this client holds at this salon.
     *
     * Expired and deactivated cards are skipped: an offer that ended should not keep
     * paying out.
     */
    @Transactional
    public void recordVisit(long businessId, long clientId) {
        try {
            List<Map<String, Object>> live = jdbc.queryForList(
                    "SELECT lc.id, lc.visits_required FROM loyalty_cards lc "
                    + "JOIN client_loyalty_cards clc ON clc.card_id = lc.id AND clc.client_id = ? "
                    + "WHERE lc.business_id = ? AND lc.active = true "
                    + "  AND (lc.valid_until IS NULL OR lc.valid_until >= CURRENT_DATE)",
                    clientId, businessId);
            for (Map<String, Object> card : live) {
                addStamps(((Number) card.get("id")).longValue(), clientId, 1);
            }
        } catch (Exception e) {
            log.warn("Could not stamp loyalty cards for client {}: {}", clientId, e.toString());
        }
    }

    /** Spends one earned free service from any of this client's cards. */
    @Transactional
    public boolean consumeReward(long businessId, long clientId) {
        Long cardId = jdbc.query(
                "SELECT clc.card_id FROM client_loyalty_cards clc JOIN loyalty_cards lc ON lc.id = clc.card_id "
                + "WHERE lc.business_id = ? AND clc.client_id = ? AND clc.rewards_available > 0 "
                + "ORDER BY lc.valid_until NULLS LAST LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, businessId, clientId);
        if (cardId == null) return false;
        return jdbc.update("UPDATE client_loyalty_cards SET rewards_available = rewards_available - 1, "
                + "rewards_used = rewards_used + 1 WHERE card_id = ? AND client_id = ? "
                + "AND rewards_available > 0", cardId, clientId) > 0;
    }

    private void addStamps(long cardId, long clientId, int count) {
        jdbc.update("INSERT INTO client_loyalty_cards (card_id, client_id, stamps) VALUES (?, ?, ?) "
                + "ON CONFLICT (card_id, client_id) DO UPDATE SET stamps = client_loyalty_cards.stamps + ?",
                cardId, clientId, count, count);
        Integer required = jdbc.queryForObject(
                "SELECT visits_required FROM loyalty_cards WHERE id = ?", Integer.class, cardId);
        if (required == null || required <= 0) return;
        // A loop, not one division: a salon can shorten a card mid-life, and someone
        // sitting on twelve stamps against a new target of five is owed two rewards.
        while (true) {
            Integer stamps = jdbc.queryForObject(
                    "SELECT stamps FROM client_loyalty_cards WHERE card_id = ? AND client_id = ?",
                    Integer.class, cardId, clientId);
            if (stamps == null || stamps < required) break;
            jdbc.update("UPDATE client_loyalty_cards SET stamps = stamps - ?, "
                    + "rewards_available = rewards_available + 1 WHERE card_id = ? AND client_id = ?",
                    required, cardId, clientId);
        }
    }

    private Map<String, Object> byId(long businessId, long cardId) {
        try {
            return jdbc.queryForMap("SELECT * FROM loyalty_cards WHERE id = ? AND business_id = ?",
                    cardId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Card not found");
        }
    }

    private void requireOwned(long businessId, long cardId) {
        byId(businessId, cardId);
    }

    private static int intOr(Object o, int fallback) {
        if (o == null) return fallback;
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return fallback;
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

    /** Only a hex colour gets through: anything else is dropped rather than rendered. */
    private static String hex(Object o) {
        if (o == null) return null;
        String v = String.valueOf(o).trim();
        return v.matches("^#[0-9a-fA-F]{6}$") ? v : null;
    }

    private static LocalDate dateOrNull(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        try {
            return LocalDate.parse(String.valueOf(o).trim());
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Every card this customer holds, across salons.
     *
     * Keyed by their email rather than a client id: the same person is a separate client
     * row at every salon they visit, and a wallet that only knew about one of them would
     * be missing most of their cards.
     */
    public List<Map<String, Object>> forCustomer(String email) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT clc.stamps, clc.rewards_available, clc.rewards_used, "
                + "lc.id AS card_id, lc.name, lc.visits_required, lc.valid_until, lc.active, "
                + "lc.color_from, lc.color_to, lc.icon, "
                + "s.name AS reward_service_name, b.id AS business_id, b.name AS business_name, "
                + "b.cover_image_url "
                + "FROM client_loyalty_cards clc "
                + "JOIN loyalty_cards lc ON lc.id = clc.card_id "
                + "JOIN clients c ON c.id = clc.client_id "
                + "JOIN businesses b ON b.id = lc.business_id "
                + "LEFT JOIN services s ON s.id = lc.reward_service_id "
                + "WHERE LOWER(c.email) = LOWER(?) AND lc.active = true "
                + "  AND (lc.valid_until IS NULL OR lc.valid_until >= CURRENT_DATE) "
                + "ORDER BY clc.rewards_available DESC, lc.valid_until NULLS LAST",
                email);
        for (Map<String, Object> row : rows) {
            Object until = row.get("valid_until");
            row.put("daysLeft", until == null ? null
                    : java.time.temporal.ChronoUnit.DAYS.between(
                            LocalDate.now(), LocalDate.parse(until.toString())));
        }
        return rows;
    }
}

package com.booksy.growth.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Memberships: a recurring plan, as opposed to a package that runs out.
 *
 * The difference matters at the till. A package is spent down and gone; a membership
 * renews, so its benefit — a standing discount, or sessions that refill each period — has
 * to be re-applied every time the member books, for as long as they keep paying.
 */
@Service
@RequiredArgsConstructor
public class MembershipService {

    private final JdbcTemplate jdbc;

    /** The plans a salon offers. */
    public List<Map<String, Object>> listForBusiness(long businessId, boolean activeOnly) {
        return jdbc.queryForList(
                "SELECT m.*, s.name AS service_name FROM memberships m "
                + "LEFT JOIN services s ON s.id = m.service_id "
                + "WHERE m.business_id = ?" + (activeOnly ? " AND m.active = true" : "")
                + " ORDER BY m.price",
                businessId);
    }

    /** The active plans for a salon's public page. */
    public List<Map<String, Object>> publicList(long businessId) {
        return jdbc.queryForList(
                "SELECT m.id, m.name, m.description, m.price, m.billing_period_months AS \"billingPeriodMonths\", "
                + "m.discount_percent AS \"discountPercent\", m.included_sessions AS \"includedSessions\", "
                + "m.service_id AS \"serviceId\", s.name AS \"serviceName\" FROM memberships m "
                + "LEFT JOIN services s ON s.id = m.service_id WHERE m.business_id = ? AND m.active = true "
                + "ORDER BY m.price", businessId);
    }

    @Transactional
    public Map<String, Object> create(long businessId, Map<String, Object> body) {
        String name = str(body.get("name"));
        if (name == null || name.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A membership needs a name");
        }
        Long id = jdbc.queryForObject(
                "INSERT INTO memberships (business_id, name, description, price, billing_period_months, "
                + "discount_percent, included_sessions, service_id, active) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class,
                businessId, name, str(body.get("description")),
                dec(body.get("price")), intOr(body.get("billingPeriodMonths"), 1),
                intOr(body.get("discountPercent"), 0), intOr(body.get("includedSessions"), 0),
                longOrNull(body.get("serviceId")), body.get("active") == null || Boolean.TRUE.equals(body.get("active")));
        return byId(businessId, id);
    }

    @Transactional
    public Map<String, Object> update(long businessId, long id, Map<String, Object> body) {
        Map<String, Object> existing = byId(businessId, id);
        jdbc.update(
                "UPDATE memberships SET name = ?, description = ?, price = ?, billing_period_months = ?, "
                + "discount_percent = ?, included_sessions = ?, service_id = ?, active = ? "
                + "WHERE id = ? AND business_id = ?",
                body.containsKey("name") ? str(body.get("name")) : existing.get("name"),
                body.containsKey("description") ? str(body.get("description")) : existing.get("description"),
                body.containsKey("price") ? dec(body.get("price")) : existing.get("price"),
                body.containsKey("billingPeriodMonths")
                        ? intOr(body.get("billingPeriodMonths"), 1) : existing.get("billing_period_months"),
                body.containsKey("discountPercent")
                        ? intOr(body.get("discountPercent"), 0) : existing.get("discount_percent"),
                body.containsKey("includedSessions")
                        ? intOr(body.get("includedSessions"), 0) : existing.get("included_sessions"),
                body.containsKey("serviceId") ? longOrNull(body.get("serviceId")) : existing.get("service_id"),
                body.containsKey("active") ? Boolean.TRUE.equals(body.get("active")) : existing.get("active"),
                id, businessId);
        return byId(businessId, id);
    }

    /**
     * Retiring a plan deactivates it rather than deleting it: existing members keep the
     * membership they are paying for, and it simply stops being sold.
     */
    @Transactional
    public void deactivate(long businessId, long id) {
        int rows = jdbc.update("UPDATE memberships SET active = false WHERE id = ? AND business_id = ?",
                id, businessId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Membership not found");
    }

    /** Who at this salon holds a membership, for the manager app. */
    public List<Map<String, Object>> membersOf(long businessId) {
        return jdbc.queryForList(
                "SELECT cm.id, cm.status, cm.started_at, cm.renews_at, cm.sessions_remaining, "
                + "cm.frozen_until, m.name AS membership_name, m.price, "
                // clients has first_name / last_name; there is no name column, so the
                // members list answered 500 and the Memberships page showed nobody.
                + "TRIM(CONCAT_WS(' ', c.first_name, c.last_name)) AS client_name, c.email AS client_email "
                + "FROM client_memberships cm "
                + "JOIN memberships m ON m.id = cm.membership_id "
                + "JOIN clients c ON c.id = cm.client_id "
                + "WHERE m.business_id = ? AND cm.status <> 'EXPIRED' "
                + "ORDER BY cm.renews_at",
                businessId);
    }

    /** Every membership this customer holds, across salons. */
    public List<Map<String, Object>> forCustomer(String email) {
        return jdbc.queryForList(
                "SELECT cm.id, cm.status, cm.started_at, cm.renews_at, cm.sessions_remaining, "
                + "m.id AS membership_id, m.name, m.description, m.price, m.billing_period_months, "
                + "m.discount_percent, m.included_sessions, "
                + "b.id AS business_id, b.name AS business_name "
                + "FROM client_memberships cm "
                + "JOIN memberships m ON m.id = cm.membership_id "
                + "JOIN businesses b ON b.id = m.business_id "
                + "JOIN clients c ON c.id = cm.client_id "
                + "WHERE LOWER(c.email) = LOWER(?) AND cm.status <> 'EXPIRED' "
                + "ORDER BY cm.renews_at",
                email);
    }

    /**
     * The customer joining a plan.
     *
     * Payment is settled at the salon, as with packages and deposits below the online
     * threshold — recording a membership the salon has not been paid for would be worse
     * than asking the member to pay on their next visit.
     */
    @Transactional
    public Map<String, Object> join(String email, long membershipId) {
        Map<String, Object> plan;
        try {
            plan = jdbc.queryForMap(
                    "SELECT m.*, b.id AS business_id FROM memberships m "
                    + "JOIN businesses b ON b.id = m.business_id WHERE m.id = ?", membershipId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Membership not found");
        }
        if (!Boolean.TRUE.equals(plan.get("active"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This membership is no longer offered");
        }
        long businessId = ((Number) plan.get("business_id")).longValue();

        List<Long> clientIds = jdbc.queryForList(
                "SELECT id FROM clients WHERE LOWER(email) = LOWER(?) AND business_id = ? "
                + "AND status NOT IN ('DELETED','ERASED') LIMIT 1",
                Long.class, email, businessId);
        if (clientIds.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Book a visit at this salon first, then join the membership.");
        }
        Integer live = jdbc.queryForObject(
                "SELECT COUNT(*) FROM client_memberships WHERE client_id = ? AND membership_id = ? "
                + "AND status <> 'EXPIRED'",
                Integer.class, clientIds.get(0), membershipId);
        if (live != null && live > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You already hold this membership");
        }

        int months = ((Number) plan.get("billing_period_months")).intValue();
        int sessions = ((Number) plan.get("included_sessions")).intValue();
        jdbc.update("INSERT INTO client_memberships (client_id, membership_id, renews_at, sessions_remaining) "
                + "VALUES (?, ?, ?, ?)",
                clientIds.get(0), membershipId, LocalDateTime.now().plusMonths(months), sessions);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("joined", true);
        out.put("renewsAt", LocalDateTime.now().plusMonths(months).toString());
        out.put("message", "You are a member. Your first payment is taken at the salon.");
        return out;
    }

    /**
     * FG-W4-08: the salon freezes a member's plan for {@code days}. The renewal moves by the same
     * days, so the member keeps every paid day, and online booking at this salon is closed until
     * the freeze ends.
     */
    @Transactional
    public Map<String, Object> freeze(long businessId, long clientMembershipId, int days) {
        if (days < 1 || days > 90) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A freeze lasts 1 to 90 days");
        }
        int rows = jdbc.update(
                "UPDATE client_memberships SET frozen_until = now() + make_interval(days => ?), "
                + "renews_at = renews_at + make_interval(days => ?) "
                + "WHERE id = ? AND status IN ('ACTIVE', 'CANCELLING') AND membership_id IN "
                + "(SELECT id FROM memberships WHERE business_id = ?) "
                + "AND (frozen_until IS NULL OR frozen_until <= now())",
                days, days, clientMembershipId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No membership to freeze, or it is already frozen");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("frozen", true);
        out.put("days", days);
        return out;
    }

    /**
     * Cancelling stops the renewal; it does not end the membership today. Somebody who has
     * paid for this period keeps what they paid for.
     */
    @Transactional
    public Map<String, Object> cancel(String email, long clientMembershipId) {
        int rows = jdbc.update(
                "UPDATE client_memberships SET status = 'CANCELLING', cancelled_at = now() "
                + "WHERE id = ? AND status = 'ACTIVE' AND client_id IN "
                + "(SELECT id FROM clients WHERE LOWER(email) = LOWER(?))",
                clientMembershipId, email);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No active membership with that id");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cancelled", true);
        out.put("message", "It stays active until the end of the period you have paid for.");
        return out;
    }

    private Map<String, Object> byId(long businessId, long id) {
        try {
            return jdbc.queryForMap("SELECT * FROM memberships WHERE id = ? AND business_id = ?", id, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Membership not found");
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static BigDecimal dec(Object o) {
        if (o == null) return BigDecimal.ZERO;
        return new BigDecimal(String.valueOf(o));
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

    /**
     * Spends a membership at the till.
     *
     * A membership pays out in one of two shapes and the till has to try both: sessions
     * that refill each period are spent one at a time; a standing discount is returned so
     * the sale can price the line. Sessions are taken first — a plan with both should not
     * charge a discounted price while sessions sit unused.
     *
     * @return the discount percent (0 when a session was spent instead), or empty when
     *         this client has no live membership covering the service
     */
    @Transactional
    public java.util.Optional<Integer> consumeBenefit(long clientId, Long serviceId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT cm.id, cm.sessions_remaining, m.discount_percent, m.included_sessions "
                + "FROM client_memberships cm JOIN memberships m ON m.id = cm.membership_id "
                + "WHERE cm.client_id = ? AND cm.status <> 'EXPIRED' AND cm.renews_at > now() "
                + "  AND (? IS NULL OR NOT EXISTS (SELECT 1 FROM membership_services ms "
                + "       WHERE ms.membership_id = m.id) "
                + "       OR EXISTS (SELECT 1 FROM membership_services ms "
                + "                  WHERE ms.membership_id = m.id AND ms.service_id = ?)) "
                + "ORDER BY cm.started_at ASC",
                clientId, serviceId, serviceId);
        if (rows.isEmpty()) return java.util.Optional.empty();

        for (Map<String, Object> row : rows) {
            int left = ((Number) row.get("sessions_remaining")).intValue();
            if (left > 0) {
                jdbc.update("UPDATE client_memberships SET sessions_remaining = sessions_remaining - 1 "
                        + "WHERE id = ?", ((Number) row.get("id")).longValue());
                return java.util.Optional.of(0);
            }
        }
        int discount = ((Number) rows.get(0).get("discount_percent")).intValue();
        // Sessions all used and no discount to fall back on: the membership covers nothing
        // more this period, which is not the same as not having one.
        return discount > 0 ? java.util.Optional.of(discount) : java.util.Optional.empty();
    }

    /** Enrolment from the till, where the salon has already taken the money. */
    @Transactional
    public long enrol(long clientId, long membershipId) {
        Map<String, Object> plan;
        try {
            plan = jdbc.queryForMap("SELECT * FROM memberships WHERE id = ?", membershipId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Membership not found");
        }
        int months = ((Number) plan.get("billing_period_months")).intValue();
        int sessions = ((Number) plan.get("included_sessions")).intValue();
        Long existing = jdbc.query(
                "SELECT id FROM client_memberships WHERE client_id = ? AND membership_id = ? "
                + "AND status <> 'EXPIRED' LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, clientId, membershipId);
        if (existing != null) {
            // Renewing rather than duplicating: the unique index would reject a second row,
            // and a member paying again wants another period, not another membership.
            jdbc.update("UPDATE client_memberships SET status = 'ACTIVE', cancelled_at = NULL, "
                    + "renews_at = GREATEST(renews_at, now()) + make_interval(months => ?), "
                    + "sessions_remaining = sessions_remaining + ? WHERE id = ?",
                    months, sessions, existing);
            return existing;
        }
        return jdbc.queryForObject(
                "INSERT INTO client_memberships (client_id, membership_id, renews_at, sessions_remaining) "
                + "VALUES (?, ?, now() + make_interval(months => ?), ?) RETURNING id",
                Long.class, clientId, membershipId, months, sessions);
    }

    /** The services a plan covers. Empty means every service at the salon. */
    public List<Long> servicesOf(long membershipId) {
        return jdbc.queryForList(
                "SELECT service_id FROM membership_services WHERE membership_id = ?", Long.class, membershipId);
    }

    /** Replaces a plan's covered services. */
    @Transactional
    public void setServices(long businessId, long membershipId, List<Object> serviceIds) {
        byId(businessId, membershipId);   // tenant check
        jdbc.update("DELETE FROM membership_services WHERE membership_id = ?", membershipId);
        if (serviceIds == null) return;
        for (Object raw : serviceIds) {
            Long id = longOrNull(raw);
            if (id != null) {
                jdbc.update("INSERT INTO membership_services (membership_id, service_id) VALUES (?, ?) "
                        + "ON CONFLICT DO NOTHING", membershipId, id);
            }
        }
    }
}

package com.booksy.platform.admin;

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
 * The reading half of the back office.
 *
 * {@link PlatformAdminService} is the lists and the switches — who exists, and turning
 * them on and off. This is the part support actually sits in front of: one salon or one
 * customer opened up in full, the money, the growth loops, and whether the system itself
 * is healthy. Kept separate because those are different questions asked at different
 * times, not because of any technical split.
 *
 * Every query crosses tenants, which is allowed here and nowhere else. Nothing in this
 * class writes except {@link #setSubscription} and {@link #setBusinessFeatured}, both of
 * which are audited.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformInsightsService {

    /** Real SMTP traffic only: test-account mail (routed_to set) is not platform health. */
    static final String NOTIFICATIONS_24H_SQL =
            "SELECT status, COUNT(*) AS n FROM notification_log "
            + "WHERE created_at >= now() - interval '24 hours' AND routed_to IS NULL GROUP BY status ORDER BY n DESC";

    static final String NOTIFICATION_FAILURES_SQL =
            "SELECT type, error_message, created_at FROM notification_log "
            + "WHERE status NOT IN ('SENT', 'SUPPRESSED') AND routed_to IS NULL "
            + "AND created_at >= now() - interval '7 days' ORDER BY created_at DESC LIMIT 20";

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;

    // ----- one salon, opened up -----

    /**
     * Everything support needs to answer a question about one salon without asking the
     * salon. The panel showed a name and an address, which answers nothing: the calls are
     * about a missing payout, a customer complaint, or "why can nobody book us".
     */
    public Map<String, Object> businessDetail(long id) {
        Map<String, Object> business;
        try {
            business = jdbc.queryForMap(
                    "SELECT b.*, u.email AS owner_email, u.first_name AS owner_first_name, "
                    + "u.last_name AS owner_last_name, u.phone AS owner_phone, u.is_active AS owner_active, "
                    + "u.created_at AS owner_created_at "
                    + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id WHERE b.id = ?", id);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        }

        business.put("categories", com.booksy.platform.category.BusinessCategoryLinks
                .slugsFor(jdbc, List.of(id)).getOrDefault(id, List.of()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("business", business);
        out.put("liveCheck", SalonLiveCheck.of(jdbc, id)); // LR-17 / PO-5

        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("staff", count("SELECT COUNT(*) FROM staff WHERE business_id = ? AND is_active = true", id));
        counts.put("services", count("SELECT COUNT(*) FROM services WHERE business_id = ? AND is_active = true", id));
        counts.put("clients", count("SELECT COUNT(*) FROM clients WHERE business_id = ?", id));
        counts.put("bookingsTotal", count("SELECT COUNT(*) FROM appointments WHERE business_id = ?", id));
        counts.put("bookings30d", count(
                "SELECT COUNT(*) FROM appointments WHERE business_id = ? AND appointment_date >= CURRENT_DATE - 30", id));
        counts.put("giftCards", count("SELECT COUNT(*) FROM gift_cards WHERE business_id = ?", id));
        counts.put("promoCodes", count("SELECT COUNT(*) FROM promo_codes WHERE business_id = ? AND active = true", id));
        counts.put("loyaltyCards", count("SELECT COUNT(*) FROM loyalty_cards WHERE business_id = ? AND active = true", id));
        out.put("counts", counts);

        // Cancellations and no-shows say more about a salon than its booking count does.
        out.put("bookingsByStatus", rows(
                "SELECT status, COUNT(*) AS n FROM appointments WHERE business_id = ? "
                + "AND appointment_date >= CURRENT_DATE - 90 GROUP BY status ORDER BY n DESC", id));

        out.put("revenue", one(
                "SELECT COALESCE(SUM(total), 0) AS all_time, "
                + "COALESCE(SUM(total) FILTER (WHERE sale_date >= CURRENT_DATE - 30), 0) AS last30, "
                + "COALESCE(SUM(tip_amount), 0) AS tips, "
                + "COUNT(*) AS sales "
                + "FROM sales WHERE business_id = ? AND status = 'COMPLETED'", id));

        out.put("rating", one(
                "SELECT ROUND(AVG(rating)::numeric, 2) AS average, COUNT(*) AS reviews "
                + "FROM reviews WHERE business_id = ?", id));

        out.put("subscription", one(
                "SELECT plan_key, status, current_period_end, stripe_customer_id, created_at "
                + "FROM business_subscriptions WHERE business_id = ?", id));

        out.put("staff", rows(
                "SELECT id, name, position, email, phone, is_active FROM staff "
                + "WHERE business_id = ? ORDER BY is_active DESC, name", id));

        out.put("services", rows(
                "SELECT id, name, price, duration, is_active FROM services "
                + "WHERE business_id = ? ORDER BY is_active DESC, name LIMIT 100", id));

        out.put("recentBookings", rows(
                "SELECT public_id AS id, appointment_date, start_time, status, payment_status, service_name, "
                + "client_name, price FROM appointments WHERE business_id = ? "
                + "ORDER BY appointment_date DESC, start_time DESC LIMIT 20", id));

        out.put("recentSales", rows(
                "SELECT id, sale_date, total, tip_amount, payment_method, status, client_name "
                + "FROM sales WHERE business_id = ? ORDER BY sale_date DESC, sale_time DESC LIMIT 20", id));

        out.put("offers", rows(
                "SELECT s.name AS service, s.price, s.discount_percent, s.discount_label, "
                + "s.discount_starts_on, s.discount_ends_on, "
                + "round(s.price * (100 - s.discount_percent) / 100) AS sale_price, "
                + "(s.discount_starts_on IS NULL OR s.discount_starts_on <= CURRENT_DATE) "
                + " AND (s.discount_ends_on IS NULL OR s.discount_ends_on >= CURRENT_DATE) AS running "
                + "FROM services s WHERE s.business_id = ? AND s.discount_percent IS NOT NULL "
                + "ORDER BY s.discount_percent DESC LIMIT 50", id));

        out.put("recentReviews", rows(
                "SELECT r.id, r.rating, r.comment, r.created_at, "
                + "COALESCE(u.first_name || ' ' || u.last_name, 'Customer') AS author "
                + "FROM reviews r LEFT JOIN users u ON u.id = r.user_id "
                + "WHERE r.business_id = ? ORDER BY r.created_at DESC LIMIT 10", id));

        // The last sign of life. A salon with no booking for two months is churning
        // whatever its subscription still says.
        out.put("lastBookingAt", scalar(
                "SELECT MAX(created_at) FROM appointments WHERE business_id = ?", id));

        return out;
    }

    // ----- one customer, opened up -----

    /**
     * A customer's whole history, across every salon they have ever used.
     *
     * Support gets asked "where is my booking" and "why was I charged"; a salon can only
     * see its own half of that, which is exactly why this page has to exist.
     */
    public Map<String, Object> customerDetail(long userId) {
        Map<String, Object> user;
        try {
            user = jdbc.queryForMap(
                    "SELECT id, email, first_name, last_name, phone, role, is_active, is_test, email_verified, "
                    + "preferred_locale, referral_code, created_at FROM users WHERE id = ?", userId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found");
        }
        String email = String.valueOf(user.get("email"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("user", user);
        // MULTI-ROLE: derived from owned / team salons; users.role above stays the legacy label.
        out.put("contexts", AdminUserContexts.forUser(jdbc, userId, String.valueOf(user.get("role"))));

        out.put("bookingsByStatus", rows(
                "SELECT status, COUNT(*) AS n FROM appointments WHERE LOWER(client_email) = LOWER(?) "
                + "GROUP BY status ORDER BY n DESC", email));

        out.put("spend", one(
                "SELECT COALESCE(SUM(total), 0) AS total, COALESCE(SUM(tip_amount), 0) AS tips, COUNT(*) AS sales "
                + "FROM sales WHERE LOWER(client_email) = LOWER(?) AND status = 'COMPLETED'", email));

        out.put("salons", rows(
                "SELECT b.id, b.name, COUNT(a.id) AS bookings, MAX(a.appointment_date) AS last_visit "
                + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE LOWER(a.client_email) = LOWER(?) GROUP BY b.id, b.name "
                + "ORDER BY bookings DESC LIMIT 25", email));

        out.put("recentBookings", rows(
                "SELECT a.public_id AS id, a.appointment_date, a.start_time, a.status, a.payment_status, "
                + "a.service_name, a.price, b.name AS business_name "
                + "FROM appointments a LEFT JOIN businesses b ON b.id = a.business_id "
                + "WHERE LOWER(a.client_email) = LOWER(?) "
                + "ORDER BY a.appointment_date DESC, a.start_time DESC LIMIT 25", email));

        out.put("reviews", rows(
                "SELECT r.id, r.rating, r.comment, r.created_at, b.name AS business_name "
                + "FROM reviews r LEFT JOIN businesses b ON b.id = r.business_id "
                + "WHERE r.user_id = ? ORDER BY r.created_at DESC LIMIT 25", userId));

        out.put("giftCards", rows(
                "SELECT g.code, g.initial_amount, g.balance, g.status, g.expires_at, b.name AS business_name "
                + "FROM gift_cards g LEFT JOIN businesses b ON b.id = g.business_id "
                + "WHERE LOWER(g.issued_to_email) = LOWER(?) ORDER BY g.created_at DESC LIMIT 25", email));

        out.put("referralsMade", count(
                "SELECT COUNT(*) FROM platform_referrals WHERE referrer_user_id = ?", userId));
        out.put("referralsQualified", count(
                "SELECT COUNT(*) FROM platform_referrals WHERE referrer_user_id = ? AND status = 'QUALIFIED'", userId));
        out.put("referredBy", one(
                "SELECT u.id, u.email, p.code, p.status, p.created_at FROM platform_referrals p "
                + "JOIN users u ON u.id = p.referrer_user_id WHERE p.referred_user_id = ?", userId));

        return out;
    }

    // ----- the money -----

    /**
     * What the platform processed, by month, country, method and salon.
     *
     * Gross, not our revenue: booqi takes no commission on a booking, so the number that
     * matters operationally is what flowed through the tills — it is the thing that tells
     * you a country is working before the subscriptions do.
     */
    public Map<String, Object> finance(String from, String to) {
        LocalDate start = parseDate(from, LocalDate.now().minusMonths(12).withDayOfMonth(1));
        LocalDate end = parseDate(to, LocalDate.now());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", start.toString());
        out.put("to", end.toString());

        out.put("totals", one(
                "SELECT COALESCE(SUM(total), 0) AS gross, COALESCE(SUM(tip_amount), 0) AS tips, "
                + "COALESCE(SUM(discount_amount), 0) AS discounts, COUNT(*) AS sales, "
                + "COALESCE(AVG(total), 0) AS average_sale "
                + "FROM sales WHERE status = 'COMPLETED' AND sale_date BETWEEN ? AND ?", start, end));

        out.put("refunds", one(
                "SELECT COALESCE(SUM(amount), 0) AS total, COUNT(*) AS count FROM refunds "
                + "WHERE created_at::date BETWEEN ? AND ?", start, end));

        // The equally long window right before this one, for the "Fərq" strip: same definition as totals (gross, sales).
        long days = java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1;
        LocalDate prevEnd = start.minusDays(1);
        LocalDate prevStart = prevEnd.minusDays(Math.max(days, 1) - 1);
        Map<String, Object> prevRow = one(
                "SELECT COALESCE(SUM(total), 0) AS gross, COUNT(*) AS sales "
                + "FROM sales WHERE status = 'COMPLETED' AND sale_date BETWEEN ? AND ?", prevStart, prevEnd);
        Map<String, Object> previous = new LinkedHashMap<>(prevRow == null ? Map.of() : prevRow);
        previous.put("from", prevStart.toString());
        previous.put("to", prevEnd.toString());
        out.put("previous", previous);

        out.put("byMonth", rows(
                "SELECT to_char(date_trunc('month', sale_date), 'YYYY-MM') AS month, "
                + "COALESCE(SUM(total), 0) AS gross, COUNT(*) AS sales "
                + "FROM sales WHERE status = 'COMPLETED' AND sale_date BETWEEN ? AND ? "
                + "GROUP BY 1 ORDER BY 1", start, end));

        out.put("byCountry", rows(
                "SELECT COALESCE(b.country_code, '??') AS country, COALESCE(b.currency, '') AS currency, "
                + "COALESCE(SUM(s.total), 0) AS gross, COUNT(s.id) AS sales, COUNT(DISTINCT b.id) AS businesses "
                + "FROM sales s JOIN businesses b ON b.id = s.business_id "
                + "WHERE s.status = 'COMPLETED' AND s.sale_date BETWEEN ? AND ? "
                + "GROUP BY 1, 2 ORDER BY gross DESC", start, end));

        // Split tenders live in sale_payments; sales predating that carry one method on
        // the sale itself. Reporting only the first would quietly halve the totals.
        out.put("byMethod", rows(
                "SELECT method, SUM(amount) AS amount, COUNT(*) AS payments FROM ("
                + "  SELECT p.method, p.amount FROM sale_payments p JOIN sales s ON s.id = p.sale_id "
                + "  WHERE s.status = 'COMPLETED' AND s.sale_date BETWEEN ? AND ?"
                + "  UNION ALL"
                + "  SELECT COALESCE(s.payment_method, 'CASH') AS method, s.total AS amount FROM sales s "
                + "  WHERE s.status = 'COMPLETED' AND s.sale_date BETWEEN ? AND ? "
                + "    AND NOT EXISTS (SELECT 1 FROM sale_payments p WHERE p.sale_id = s.id)"
                + ") t GROUP BY method ORDER BY amount DESC", start, end, start, end));

        // A-25: who made the bookings in this window — booqi online (web) vs the salon (hub).
        // 'unknown' is everything created before booking_source was recorded (V142).
        out.put("bySource", rows(
                "SELECT COALESCE(a.booking_source, 'unknown') AS source, COUNT(*) AS bookings, "
                + "COUNT(*) FILTER (WHERE a.status NOT IN ('CANCELLED', 'NO_SHOW')) AS kept, "
                + "COALESCE(SUM(a.price) FILTER (WHERE a.status NOT IN ('CANCELLED', 'NO_SHOW')), 0) AS value "
                + "FROM appointments a WHERE a.created_at::date BETWEEN ? AND ? "
                + "GROUP BY 1 ORDER BY bookings DESC", start, end));

        out.put("topBusinesses", rows(
                "SELECT b.id, b.name, b.country_code, b.currency, COALESCE(SUM(s.total), 0) AS gross, "
                + "COUNT(s.id) AS sales "
                + "FROM sales s JOIN businesses b ON b.id = s.business_id "
                + "WHERE s.status = 'COMPLETED' AND s.sale_date BETWEEN ? AND ? "
                + "GROUP BY b.id, b.name, b.country_code, b.currency ORDER BY gross DESC LIMIT 25", start, end));

        return out;
    }

    // ----- subscriptions -----

    public List<Map<String, Object>> subscriptions(String status) {
        StringBuilder sql = new StringBuilder(
                "SELECT b.id AS business_id, b.name, b.country_code, b.currency, b.suspended_at, "
                + "s.plan_key, s.status, s.current_period_end, s.stripe_customer_id, s.created_at, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id "
                + " AND a.appointment_date >= CURRENT_DATE - 30) AS bookings30d "
                + "FROM businesses b LEFT JOIN business_subscriptions s ON s.business_id = b.id WHERE 1 = 1");
        List<Object> args = new java.util.ArrayList<>();
        if (status != null && !status.isBlank()) {
            if ("NONE".equalsIgnoreCase(status)) {
                sql.append(" AND s.business_id IS NULL");
            } else {
                sql.append(" AND s.status = ?");
                args.add(status.toUpperCase());
            }
        }
        sql.append(" ORDER BY s.current_period_end NULLS LAST, b.name LIMIT 500");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /**
     * Support moving a salon between plans by hand: a migrated account, a agreed trial
     * extension, a payment taken outside Stripe. It writes our row only — Stripe is not
     * touched, so the next webhook is still the source of truth for a Stripe-billed one.
     */
    @Transactional
    public void setSubscription(String actor, long businessId, String planKey, String status, String periodEnd) {
        if (planKey == null || planKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A plan is required");
        }
        String state = status == null || status.isBlank() ? "ACTIVE" : status.toUpperCase();
        if (!List.of("TRIALING", "ACTIVE", "PAST_DUE", "CANCELLED").contains(state)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown subscription status");
        }
        java.sql.Timestamp end = null;
        if (periodEnd != null && !periodEnd.isBlank()) {
            end = java.sql.Timestamp.valueOf(parseDate(periodEnd, LocalDate.now()).atStartOfDay());
        }
        jdbc.update(
                "INSERT INTO business_subscriptions (business_id, plan_key, status, current_period_end) "
                + "VALUES (?, ?, ?, ?) ON CONFLICT (business_id) DO UPDATE SET plan_key = EXCLUDED.plan_key, "
                + "status = EXCLUDED.status, current_period_end = EXCLUDED.current_period_end, updated_at = now()",
                businessId, planKey, state, end);
        admin.audit(actor, "subscription.set", "business", String.valueOf(businessId), planKey + " " + state);
    }

    /**
     * Featuring is the one lever that changes what customers see first, so it is time
     * boxed: a date, not a boolean. A salon featured "until we remember to turn it off"
     * stays featured forever.
     */
    @Transactional
    public void setBusinessFeatured(String actor, long businessId, String until) {
        java.sql.Timestamp end = null;
        if (until != null && !until.isBlank()) {
            end = java.sql.Timestamp.valueOf(parseDate(until, LocalDate.now()).atStartOfDay());
        }
        int rows = jdbc.update("UPDATE businesses SET featured_until = ? WHERE id = ?", end, businessId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        admin.audit(actor, end == null ? "business.unfeature" : "business.feature",
                "business", String.valueOf(businessId), until);
    }

    // ----- growth loops -----

    /** Referrals, promo codes, gift cards and loyalty: whether the loops are turning. */
    public Map<String, Object> growth() {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("referrals", one(
                "SELECT COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE status = 'QUALIFIED') AS qualified, "
                + "COUNT(*) FILTER (WHERE status = 'PENDING') AS pending, "
                + "COUNT(*) FILTER (WHERE created_at >= now() - interval '30 days') AS last30, "
                + "COALESCE(SUM(reward_points), 0) AS points_paid "
                + "FROM platform_referrals"));

        out.put("topReferrers", rows(
                "SELECT u.id, u.email, u.first_name, u.last_name, COUNT(p.id) AS referrals, "
                + "COUNT(p.id) FILTER (WHERE p.status = 'QUALIFIED') AS qualified "
                + "FROM platform_referrals p JOIN users u ON u.id = p.referrer_user_id "
                + "GROUP BY u.id, u.email, u.first_name, u.last_name ORDER BY referrals DESC LIMIT 20"));

        out.put("referralsByMonth", rows(
                "SELECT to_char(date_trunc('month', created_at), 'YYYY-MM') AS month, COUNT(*) AS n, "
                + "COUNT(*) FILTER (WHERE status = 'QUALIFIED') AS qualified "
                + "FROM platform_referrals WHERE created_at >= now() - interval '12 months' "
                + "GROUP BY 1 ORDER BY 1"));

        out.put("giftCards", one(
                "SELECT COUNT(*) AS issued, COALESCE(SUM(initial_amount), 0) AS issued_value, "
                + "COALESCE(SUM(balance), 0) AS outstanding, "
                + "COUNT(*) FILTER (WHERE status = 'REDEEMED') AS redeemed FROM gift_cards"));

        out.put("promoCodes", one(
                "SELECT COUNT(*) AS total, COUNT(*) FILTER (WHERE active = true) AS active, "
                + "COALESCE(SUM(uses), 0) AS uses FROM promo_codes"));

        out.put("loyalty", one(
                "SELECT (SELECT COUNT(*) FROM loyalty_cards WHERE active = true) AS cards, "
                + "(SELECT COUNT(*) FROM client_loyalty_cards) AS holders, "
                + "(SELECT COALESCE(SUM(stamps), 0) FROM client_loyalty_cards) AS stamps, "
                + "(SELECT COALESCE(SUM(rewards_used), 0) FROM client_loyalty_cards) AS rewards_used"));

        // Offers are the newest growth lever and the only one that costs the salon money
        // directly, so the platform view has to show what is being given away, not just
        // how many salons are running something.
        out.put("offers", one(
                "SELECT COUNT(DISTINCT s.business_id) AS salons, COUNT(*) AS services, "
                + "ROUND(AVG(s.discount_percent), 1) AS average_percent, "
                + "MAX(s.discount_percent) AS deepest "
                + "FROM services s WHERE s.discount_percent IS NOT NULL "
                + "AND (s.discount_starts_on IS NULL OR s.discount_starts_on <= CURRENT_DATE) "
                + "AND (s.discount_ends_on   IS NULL OR s.discount_ends_on   >= CURRENT_DATE) "
                + "AND COALESCE(s.is_active, true)"));

        // What the offers actually cost, from the list price recorded on each booking.
        out.put("offerImpact", one(
                "SELECT COUNT(*) AS discounted_bookings, "
                + "COALESCE(SUM(list_price - price), 0) AS given_away, "
                + "COALESCE(SUM(price), 0) AS revenue "
                + "FROM appointments WHERE list_price IS NOT NULL "
                + "AND appointment_date >= CURRENT_DATE - 90 AND status <> 'CANCELLED'"));

        out.put("deepestOffers", rows(
                "SELECT b.id, b.name, b.country_code, s.name AS service, s.discount_percent, "
                + "s.discount_ends_on, s.price "
                + "FROM services s JOIN businesses b ON b.id = s.business_id "
                + "WHERE s.discount_percent IS NOT NULL "
                + "AND (s.discount_starts_on IS NULL OR s.discount_starts_on <= CURRENT_DATE) "
                + "AND (s.discount_ends_on   IS NULL OR s.discount_ends_on   >= CURRENT_DATE) "
                + "AND COALESCE(s.is_active, true) "
                + "ORDER BY s.discount_percent DESC LIMIT 20"));

        out.put("campaigns", one(
                "SELECT COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE created_at >= now() - interval '30 days') AS last30 "
                + "FROM marketing_campaigns"));

        return out;
    }

    // ----- one box, everything -----

    /**
     * The back office had nine lists and no way to start from "a customer emailed me this
     * address". This takes any of an address, a phone, a salon name or a booking id and
     * says which of them it matched.
     */
    public Map<String, Object> search(String query) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (query == null || query.trim().length() < 2) {
            out.put("businesses", List.of());
            out.put("customers", List.of());
            out.put("staff", List.of());
            out.put("bookings", List.of());
            return out;
        }
        String like = "%" + query.trim().toLowerCase() + "%";

        out.put("businesses", rows(
                "SELECT id, name, address, country_code, status, suspended_at FROM businesses "
                + "WHERE LOWER(name) LIKE ? OR LOWER(COALESCE(address, '')) LIKE ? "
                + "OR COALESCE(phone, '') LIKE ? ORDER BY name LIMIT 10", like, like, like));

        out.put("customers", rows(
                "SELECT id, email, first_name, last_name, phone, role, is_active FROM users "
                + "WHERE LOWER(email) LIKE ? OR LOWER(COALESCE(first_name || ' ' || last_name, '')) LIKE ? "
                + "OR COALESCE(phone, '') LIKE ? ORDER BY created_at DESC LIMIT 10", like, like, like));

        out.put("staff", rows(
                "SELECT s.id, s.name, s.position, s.email, b.id AS business_id, b.name AS business_name "
                + "FROM staff s LEFT JOIN businesses b ON b.id = s.business_id "
                + "WHERE LOWER(s.name) LIKE ? OR LOWER(COALESCE(s.email, '')) LIKE ? LIMIT 10", like, like));

        java.util.UUID bookingId = null;
        try {
            bookingId = java.util.UUID.fromString(query.trim());
        } catch (IllegalArgumentException ignored) { /* not an id, search by name instead */ }
        out.put("bookings", bookingId != null
                ? rows("SELECT a.public_id AS id, a.appointment_date, a.start_time, a.status, a.service_name, "
                       + "a.client_name, a.client_email, b.name AS business_name "
                       + "FROM appointments a LEFT JOIN businesses b ON b.id = a.business_id "
                       + "WHERE a.public_id = ?", bookingId)
                : rows("SELECT a.public_id AS id, a.appointment_date, a.start_time, a.status, a.service_name, "
                       + "a.client_name, a.client_email, b.name AS business_name "
                       + "FROM appointments a LEFT JOIN businesses b ON b.id = a.business_id "
                       + "WHERE LOWER(COALESCE(a.client_email, '')) LIKE ? OR LOWER(COALESCE(a.client_name, '')) LIKE ? "
                       + "ORDER BY a.appointment_date DESC LIMIT 10", like, like));

        return out;
    }

    // ----- is the system itself alright -----

    /**
     * The questions you ask at 9am: did anything run overnight, is mail going out, is
     * anything stuck. Reads only — a health page that can restart things is a foot gun.
     */
    public Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("schemaVersion", scalar(
                "SELECT version FROM flyway_schema_history WHERE success = true ORDER BY installed_rank DESC LIMIT 1"));

        Map<String, Object> volume = new LinkedHashMap<>();
        volume.put("users", count("SELECT COUNT(*) FROM users"));
        volume.put("businesses", count("SELECT COUNT(*) FROM businesses"));
        volume.put("appointments", count("SELECT COUNT(*) FROM appointments"));
        volume.put("sales", count("SELECT COUNT(*) FROM sales"));
        volume.put("reviews", count("SELECT COUNT(*) FROM reviews"));
        out.put("volume", volume);

        out.put("notifications24h", rows(NOTIFICATIONS_24H_SQL));

        out.put("notificationFailures", rows(NOTIFICATION_FAILURES_SQL));

        // A booking whose day has passed and which nobody ever confirmed or closed. The
        // no-show sweeper should have taken these; a growing number means it is not running.
        out.put("stuckBookings", count(
                "SELECT COUNT(*) FROM appointments WHERE status IN ('PENDING', 'CONFIRMED') "
                + "AND appointment_date < CURRENT_DATE - 1"));

        out.put("lastActivity", one(
                "SELECT (SELECT MAX(created_at) FROM appointments) AS last_booking, "
                + "(SELECT MAX(created_at) FROM sales) AS last_sale, "
                + "(SELECT MAX(created_at) FROM users) AS last_signup, "
                + "(SELECT MAX(created_at) FROM notification_log) AS last_notification"));

        out.put("devices", one(
                "SELECT COUNT(*) AS total, COUNT(DISTINCT owner_email) AS users FROM device_tokens WHERE active"));

        return out;
    }

    // ----- helpers -----

    /**
     * One row or null, never an exception.
     *
     * A missing subscription or an empty gift-card table is a normal state of the world;
     * a detail page that 500s because a salon has never taken a payment is not.
     */
    private Map<String, Object> one(String sql, Object... args) {
        try {
            List<Map<String, Object>> found = jdbc.queryForList(sql, args);
            return found.isEmpty() ? null : found.get(0);
        } catch (Exception e) {
            log.warn("admin query failed: {}", e.toString());
            return null;
        }
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            log.warn("admin query failed: {}", e.toString());
            return List.of();
        }
    }

    private Object scalar(String sql, Object... args) {
        try {
            return jdbc.queryForObject(sql, Object.class, args);
        } catch (Exception e) {
            return null;
        }
    }

    private long count(String sql, Object... args) {
        try {
            Long n = jdbc.queryForObject(sql, Long.class, args);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    private static LocalDate parseDate(String value, LocalDate fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return LocalDate.parse(value.trim());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dates must be YYYY-MM-DD");
        }
    }
}

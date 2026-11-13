package com.booksy.platform.admin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Every booking's money, in one place, for when a payment has gone wrong.
 *
 * <p>The back office could already answer "how much did we turn over" (FinancePage) and
 * "what do we owe this salon" (PayoutsPage). Neither answers the question actually asked
 * when somebody writes in: <em>what happened to this payment</em>. That took a database
 * session, which meant payment problems waited for a developer.
 *
 * <p>So this is deliberately not an analytics view. It is a list of bookings with money
 * attached and a diagnosis on each one, filterable down to the handful that are wrong.
 */
@Service
@RequiredArgsConstructor
public class PlatformPaymentsService {

    private final JdbcTemplate jdbc;

    /**
     * The states worth separating, in the order somebody triaging would work through them.
     *
     * <p>Each is a real failure with a different fix, which is why they are not collapsed
     * into "unpaid":
     *
     * <ul>
     *   <li>{@code STUCK_ON_PLATFORM} — the customer paid and the salon cannot be sent it,
     *       because it never finished Stripe onboarding. booqi is holding money that is not
     *       its own. Fixed by chasing the salon, not by touching the payment.</li>
     *   <li>{@code PAID_NO_INTENT} — marked paid with no Stripe payment behind it. Either a
     *       manual override or a webhook that landed for something that never charged;
     *       either way the books and Stripe disagree.</li>
     *   <li>{@code AWAITING_DEPOSIT} — money still to collect on a live booking. The clock
     *       is running: DepositEnforcementService cancels these.</li>
     *   <li>{@code OVERDUE_DEPOSIT} — asked for more than 24 hours ago and still unpaid.
     *       About to be cancelled, or should have been.</li>
     *   <li>{@code DEPOSIT_HELD} — paid and kept after a late cancellation. Not a problem,
     *       but it is the one people ask about most.</li>
     * </ul>
     */
    private static final String DIAGNOSIS_SQL = """
            CASE
              WHEN a.deposit_paid AND b.stripe_account_id IS NULL THEN 'STUCK_ON_PLATFORM'
              WHEN a.deposit_paid AND NOT COALESCE(b.stripe_charges_enabled, false) THEN 'STUCK_ON_PLATFORM'
              WHEN a.deposit_paid AND a.stripe_payment_intent IS NULL THEN 'PAID_NO_INTENT'
              WHEN a.deposit_forfeited_at IS NOT NULL THEN 'DEPOSIT_HELD'
              WHEN a.deposit_amount > 0 AND NOT a.deposit_paid
                   AND a.status NOT IN ('CANCELLED', 'NO_SHOW')
                   AND a.deposit_requested_at < now() - interval '24 hours' THEN 'OVERDUE_DEPOSIT'
              WHEN a.deposit_amount > 0 AND NOT a.deposit_paid
                   AND a.status NOT IN ('CANCELLED', 'NO_SHOW') THEN 'AWAITING_DEPOSIT'
              WHEN a.deposit_paid THEN 'SETTLED'
              ELSE 'NO_DEPOSIT'
            END""";

    /**
     * Bookings with money attached.
     *
     * <p>Capped at 500 rows: this is a triage screen, and an admin who needs more than 500
     * of these needs the summary below, not a longer list.
     */
    public List<Map<String, Object>> payments(String state, String query, Long businessId,
                                              String from, String to) {
        StringBuilder sql = new StringBuilder(
                "SELECT a.public_id AS id, a.business_id, b.name AS \"businessName\", "
                + "b.country_code AS \"countryCode\", "
                + "COALESCE(c.currency, b.currency) AS currency, "
                + "b.stripe_account_id AS \"stripeAccountId\", "
                + "COALESCE(b.stripe_charges_enabled, false) AS \"salonCanBePaid\", "
                + "a.client_name AS \"clientName\", a.client_email AS \"clientEmail\", "
                + "a.service_name AS \"serviceName\", "
                + "a.appointment_date AS \"appointmentDate\", a.start_time AS \"startTime\", "
                + "a.status, a.payment_status AS \"paymentStatus\", "
                + "a.price, a.deposit_amount AS \"depositAmount\", a.deposit_paid AS \"depositPaid\", "
                + "a.deposit_requested_at AS \"depositRequestedAt\", "
                + "a.deposit_forfeited_at AS \"depositForfeitedAt\", "
                + "a.deposit_forfeited_amount AS \"depositForfeitedAmount\", "
                + "a.stripe_payment_intent AS \"stripePaymentIntent\", "
                + "a.created_at AS \"createdAt\", "
                // What is still owed, so the column can be read rather than computed by eye.
                + "CASE WHEN a.deposit_paid THEN 0 ELSE COALESCE(a.deposit_amount, 0) END AS outstanding, "
                + DIAGNOSIS_SQL + " AS diagnosis "
                + "FROM appointments a "
                + "JOIN businesses b ON b.id = a.business_id "
                + "LEFT JOIN supported_countries c ON c.code = b.country_code "
                // Bookings with no money in play are noise on a payments screen.
                + "WHERE (a.deposit_amount > 0 OR a.stripe_payment_intent IS NOT NULL)");

        List<Object> args = new ArrayList<>();
        if (query != null && !query.isBlank()) {
            sql.append(" AND (LOWER(COALESCE(a.client_name, '')) LIKE ? "
                    + "OR LOWER(COALESCE(a.client_email, '')) LIKE ? "
                    + "OR LOWER(b.name) LIKE ? OR a.stripe_payment_intent = ?)");
            String like = "%" + query.trim().toLowerCase() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
            // Exact, not LIKE: an intent id is pasted in whole, from Stripe.
            args.add(query.trim());
        }
        if (businessId != null) {
            sql.append(" AND a.business_id = ?");
            args.add(businessId);
        }
        if (from != null && !from.isBlank()) {
            sql.append(" AND a.appointment_date >= CAST(? AS date)");
            args.add(from.trim());
        }
        if (to != null && !to.isBlank()) {
            sql.append(" AND a.appointment_date <= CAST(? AS date)");
            args.add(to.trim());
        }
        if (state != null && !state.isBlank() && !"all".equalsIgnoreCase(state)) {
            // Filtered on the same expression the column is built from, so what is filtered
            // and what is displayed can never drift apart.
            sql.append(" AND ").append(DIAGNOSIS_SQL).append(" = ?");
            args.add(state.trim().toUpperCase());
        }
        sql.append(" ORDER BY a.created_at DESC LIMIT 500");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /**
     * #141: every promotion running or run, across every salon.
     *
     * <p>Read-only on purpose. A salon sets its own budget and pays for its own run, so
     * there is nothing here for an administrator to price or approve — the question this
     * answers is "who is advertising, what are they spending, and is it delivering", which
     * is oversight rather than control.
     */
    public List<Map<String, Object>> promotions(String status) {
        StringBuilder sql = new StringBuilder(
                "SELECT p.id, p.business_id AS \"businessId\", b.name AS \"businessName\", "
                + "p.country_code AS \"countryCode\", p.starts_at AS \"startsAt\", p.ends_at AS \"endsAt\", "
                + "p.daily_budget AS \"dailyBudget\", p.days, p.amount, p.currency, p.status, "
                + "COALESCE(SUM(s.impressions), 0) AS impressions, "
                + "COALESCE(SUM(s.clicks), 0) AS clicks "
                + "FROM salon_promotions p "
                + "JOIN businesses b ON b.id = p.business_id "
                + "LEFT JOIN promotion_stats s ON s.promotion_id = p.id "
                + "WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank() && !"all".equalsIgnoreCase(status)) {
            sql.append(" AND p.status = ?");
            args.add(status.trim().toUpperCase());
        }
        sql.append(" GROUP BY p.id, b.name ORDER BY p.created_at DESC LIMIT 200");
        return jdbc.queryForList(sql.toString(), args.toArray());
    }

    /**
     * The numbers at the top of the screen: how much is wrong, and how much money it is.
     *
     * <p>Counts and sums come back per diagnosis and per currency. Per currency because
     * booqi operates in five of them and one added-up total would be a meaningless number
     * that somebody would eventually act on.
     */
    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("byState", jdbc.queryForList(
                "SELECT " + DIAGNOSIS_SQL + " AS diagnosis, "
                + "COALESCE(c.currency, b.currency) AS currency, "
                + "COUNT(*) AS bookings, "
                + "COALESCE(SUM(CASE WHEN a.deposit_paid THEN 0 ELSE a.deposit_amount END), 0) AS outstanding, "
                + "COALESCE(SUM(CASE WHEN a.deposit_paid THEN a.deposit_amount ELSE 0 END), 0) AS collected "
                + "FROM appointments a "
                + "JOIN businesses b ON b.id = a.business_id "
                + "LEFT JOIN supported_countries c ON c.code = b.country_code "
                + "WHERE (a.deposit_amount > 0 OR a.stripe_payment_intent IS NOT NULL) "
                + "GROUP BY 1, 2 ORDER BY 1, 2"));

        // Salons taking deposits with nowhere to be paid. The most expensive problem on this
        // screen: every booking they take adds to money booqi is holding on their behalf.
        out.put("salonsNotOnboarded", jdbc.queryForList(
                "SELECT b.id, b.name, b.country_code AS \"countryCode\", "
                + "COUNT(*) FILTER (WHERE a.deposit_paid) AS \"paidBookings\", "
                + "COALESCE(SUM(CASE WHEN a.deposit_paid THEN a.deposit_amount ELSE 0 END), 0) AS held "
                + "FROM businesses b JOIN appointments a ON a.business_id = b.id "
                + "WHERE a.deposit_amount > 0 "
                + "AND (b.stripe_account_id IS NULL OR NOT COALESCE(b.stripe_charges_enabled, false)) "
                + "GROUP BY b.id, b.name, b.country_code "
                + "HAVING COUNT(*) FILTER (WHERE a.deposit_paid) > 0 "
                + "ORDER BY held DESC LIMIT 50"));
        return out;
    }
}

package com.booksy.catalog.service;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.notification.api.PlatformMessageApi;

/**
 * Telling people a salon has cut a price.
 *
 * An offer nobody is told about only reaches customers already scrolling; the point of a
 * cut price is to bring back somebody who was not thinking about booking. The audience is
 * the people who already know the salon — its past clients and the customers who saved it
 * — and nobody else. A platform-wide blast about one salon's Tuesday sale is how an app
 * teaches people to turn notifications off.
 *
 * Three guards, all of them about not becoming spam:
 * <ul>
 *   <li>one send per salon per week, so editing twenty services sends one push, not twenty;</li>
 *   <li>only offers that are actually running today;</li>
 *   <li>never at the cost of the save that triggered it — a failed push must not fail the
 *       salon's own edit.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OfferAnnouncementService {

    /**
     * A salon can announce once a week.
     *
     * Long enough that a weekly sale is one message, short enough that a genuinely new
     * offer next month still gets through.
     */
    private static final int QUIET_DAYS = 7;

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;

    /**
     * Announce whatever this salon currently has running, if anything, and if it has not
     * announced recently.
     *
     * Never throws: it is called from the salon's own save.
     */
    @Transactional
    public void announce(long businessId) {
        try {
            Map<String, Object> offer = bestRunningOffer(businessId);
            if (offer == null) return;

            int claimed = jdbc.update(
                    "UPDATE businesses SET offer_notified_at = now() WHERE id = ? "
                    + "AND (offer_notified_at IS NULL OR offer_notified_at < now() - interval '"
                    + QUIET_DAYS + " days')",
                    businessId);
            // Somebody else already announced inside the quiet window — including this
            // same salon a moment ago, which is what makes editing service after service
            // send one push rather than one each.
            if (claimed == 0) return;

            String salon = jdbc.queryForObject("SELECT name FROM businesses WHERE id = ?", String.class, businessId);
            int percent = (int) Math.round(((Number) offer.get("discount_percent")).doubleValue());
            String label = (String) offer.get("discount_label");
            String service = (String) offer.get("name");

            String title = salon == null ? "A salon you know has an offer" : salon;
            // The service is the hook, not the salon: "20% off colour" is a reason to open
            // the app, "Studio Nova has an offer" is not.
            String body = label != null && !label.isBlank()
                    ? label + " on " + service
                    : percent + "% off " + service;

            List<String> audience = audienceFor(businessId);
            if (audience.isEmpty()) return;

            // After the salon's own save commits, never before. The claim above has to be
            // inside the transaction so two concurrent edits cannot both win it, but a
            // push cannot be taken back — sending one for a save that then rolls back
            // advertises an offer that does not exist.
            if (org.springframework.transaction.support.TransactionSynchronizationManager
                    .isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                        new org.springframework.transaction.support.TransactionSynchronization() {
                            @Override
                            public void afterCommit() {
                                send(businessId, audience, title, body);
                            }
                        });
            } else {
                send(businessId, audience, title, body);
            }
        } catch (Exception e) {
            log.warn("Could not announce offer for business {}: {}", businessId, e.toString());
        }
    }

    /** Never at the cost of the caller: a failed push must not fail the salon's edit. */
    private void send(long businessId, List<String> audience, String title, String body) {
        try {
            int pushed = messages.broadcastPush(audience, title, body);
            log.info("Announced offer for business {} to {} people, {} devices",
                    businessId, audience.size(), pushed);
        } catch (Exception e) {
            log.warn("Could not push offer for business {}: {}", businessId, e.toString());
        }
    }

    /**
     * The biggest offer running today, which is the one worth announcing.
     *
     * A salon with 10% off one service and 40% off another is advertising the 40%.
     */
    private Map<String, Object> bestRunningOffer(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT name, discount_percent, discount_label FROM services "
                + "WHERE business_id = ? AND COALESCE(is_active, true) AND COALESCE(is_visible, true) "
                + "AND discount_percent IS NOT NULL "
                + "AND (discount_starts_on IS NULL OR discount_starts_on <= CURRENT_DATE) "
                + "AND (discount_ends_on   IS NULL OR discount_ends_on   >= CURRENT_DATE) "
                + "ORDER BY discount_percent DESC LIMIT 1",
                businessId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * Who already knows this salon: everyone who has booked it, and everyone who saved it.
     *
     * Deliberately not "every customer in the city". A push about a salon somebody has
     * never heard of is the reason people turn them off, and it would cost this product
     * far more than one salon's Tuesday is worth.
     */
    private List<String> audienceFor(long businessId) {
        return jdbc.queryForList(
                "SELECT DISTINCT email FROM ("
                + "  SELECT LOWER(a.client_email) AS email FROM appointments a "
                + "   WHERE a.business_id = ? AND a.client_email IS NOT NULL "
                + "     AND a.status <> 'CANCELLED'"
                + "  UNION"
                + "  SELECT LOWER(f.user_email) AS email FROM client_favorites f WHERE f.business_id = ?"
                + ") people "
                // Only accounts that still exist and are still open. An erased customer's
                // placeholder address must never be messaged.
                + "WHERE EXISTS (SELECT 1 FROM users u WHERE LOWER(u.email) = people.email "
                + "              AND u.is_active AND u.email NOT LIKE '%@booqi.invalid')",
                String.class, businessId, businessId);
    }

    /**
     * Offers that start today.
     *
     * A salon that sets up a sale a week in advance should have it announced when it
     * begins, not when it was typed in — which is the only reason this runs on a clock
     * rather than purely on save.
     */
    @Scheduled(cron = "0 15 9 * * *")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "offerAnnouncements", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void announceOffersStartingToday() {
        try {
            List<Long> businesses = jdbc.queryForList(
                    "SELECT DISTINCT business_id FROM services "
                    + "WHERE discount_percent IS NOT NULL AND discount_starts_on = CURRENT_DATE",
                    Long.class);
            for (Long businessId : businesses) {
                announce(businessId);
            }
        } catch (Exception e) {
            log.warn("Could not sweep offers starting today: {}", e.toString());
        }
    }
}

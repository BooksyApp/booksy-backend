package com.booksy.catalog.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Putting a service on offer.
 *
 * Promo codes already existed, but a code is something a customer has to already know: it
 * does nothing for the salon trying to fill a quiet Tuesday, and nothing on the card that
 * makes anybody stop scrolling. This is the other half — a price the salon has cut, shown
 * as a cut price everywhere it appears.
 *
 * Kept out of {@code ServiceDto} deliberately. That record is built in a dozen places and
 * widening it to carry four more fields would change every one of them for a feature only
 * two screens care about.
 */
@Service
@RequiredArgsConstructor
public class ServiceDiscountService {

    private final JdbcTemplate jdbc;
    private final OfferAnnouncementService announcements;

    /**
     * Every service the salon sells, with whatever offer is on it.
     *
     * All of them, not only the discounted ones: this is the screen where a salon decides
     * what to put on offer, so it has to show what is available to discount.
     */
    public List<Map<String, Object>> forBusiness(long businessId) {
        return jdbc.queryForList(
                "SELECT s.id, s.name, s.price, s.duration, s.is_active, "
                + "s.discount_percent, s.discount_starts_on, s.discount_ends_on, s.discount_label, "
                // Whether it is actually running today, rather than merely set. A salon
                // looking at this screen wants to know which of its offers are live.
                + "(s.discount_percent IS NOT NULL "
                + " AND (s.discount_starts_on IS NULL OR s.discount_starts_on <= CURRENT_DATE) "
                + " AND (s.discount_ends_on   IS NULL OR s.discount_ends_on   >= CURRENT_DATE)) AS running, "
                + "CASE WHEN s.discount_percent IS NOT NULL "
                + "     THEN round(s.price * (100 - s.discount_percent) / 100) END AS sale_price "
                + "FROM services s WHERE s.business_id = ? "
                + "AND COALESCE(s.is_active, true) = true ORDER BY s.name",
                businessId);
    }

    /**
     * Set the offer, or clear it by sending no percentage.
     *
     * The window is optional at both ends: no start means it runs from today, no end means
     * it runs until the salon stops it — which is what a permanent "new client price" is.
     */
    @Transactional
    public void set(long businessId, long serviceId, Double percent, String startsOn, String endsOn, String label) {
        Long owner;
        try {
            owner = jdbc.queryForObject("SELECT business_id FROM services WHERE id = ?", Long.class, serviceId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such service");
        }
        // The tenant filter scopes the request to one business; this stops a well-formed
        // request from discounting somebody else's menu.
        if (owner == null || owner != businessId) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "That service belongs to another salon");
        }

        if (percent == null) {
            jdbc.update(
                    "UPDATE services SET discount_percent = NULL, discount_starts_on = NULL, "
                    + "discount_ends_on = NULL, discount_label = NULL, updated_at = now() WHERE id = ?",
                    serviceId);
            return;
        }
        if (percent <= 0 || percent > 90) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "A discount is between 1% and 90%. To stop an offer, remove it.");
        }
        LocalDate from = parse(startsOn);
        LocalDate to = parse(endsOn);
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The offer ends before it starts");
        }
        jdbc.update(
                "UPDATE services SET discount_percent = ?, discount_starts_on = ?, discount_ends_on = ?, "
                + "discount_label = ?, updated_at = now() WHERE id = ?",
                percent, from, to,
                label == null || label.isBlank() ? null : label.trim(), serviceId);
        // An offer nobody is told about only reaches people already scrolling. Guarded to
        // one send a week inside, so editing service after service sends one push.
        announcements.announce(businessId);
    }

    /**
     * The same offer across the whole menu, which is how a salon runs a sale.
     *
     * Setting twenty services one at a time is the kind of task people give up halfway
     * through, and half a sale is worse than none.
     */
    @Transactional
    public int setAll(long businessId, Double percent, String startsOn, String endsOn, String label) {
        if (percent == null) {
            return jdbc.update(
                    "UPDATE services SET discount_percent = NULL, discount_starts_on = NULL, "
                    + "discount_ends_on = NULL, discount_label = NULL, updated_at = now() "
                    + "WHERE business_id = ?", businessId);
        }
        if (percent <= 0 || percent > 90) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A discount is between 1% and 90%.");
        }
        LocalDate from = parse(startsOn);
        LocalDate to = parse(endsOn);
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The offer ends before it starts");
        }
        int changed = jdbc.update(
                "UPDATE services SET discount_percent = ?, discount_starts_on = ?, discount_ends_on = ?, "
                + "discount_label = ?, updated_at = now() WHERE business_id = ? "
                + "AND COALESCE(is_active, true) = true",
                percent, from, to, label == null || label.isBlank() ? null : label.trim(), businessId);
        announcements.announce(businessId);
        return changed;
    }

    private static LocalDate parse(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value.trim());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dates must be YYYY-MM-DD");
        }
    }
}

package com.booksy.booking.service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * #153: "clients for a business" was implemented twice with divergent SQL and a
 * copy-pasted DTO builder (BookingController + ClientController). This is the single
 * source: one query, one {@link #toDto} mapping.
 *
 * Clients are derived from appointment history (there is no first-class client record
 * for walk-ins); rows are de-duplicated by name/phone/email.
 */
@Service
@RequiredArgsConstructor
public class BusinessClientDirectory {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(BusinessClientDirectory.class);

    private final JdbcTemplate jdbc;

    /**
     * The salon's bookings with who they belong to. A booking made with only a client id
     * (no name typed) takes the name, phone and e-mail from the client record — such
     * bookings used to be dropped ({@code client_name IS NOT NULL}) and their clients were
     * missing from the list altogether.
     *
     * <p>Who a row belongs to: statistics used to be partitioned by the client's NAME alone,
     * so two different people called "Anna" each showed both their visits. The account link
     * is the identity when there is one, then the email, then the phone; the name only for a
     * walk-in with nothing else.
     */
    private static final String KEYED_CTES =
            "appts AS MATERIALIZED (SELECT a.id, a.public_id, a.appointment_date, a.start_time, a.end_time, "
            + "a.status, a.payment_status, a.price, a.notes, a.service_name, a.service_id, a.staff_id, "
            + "NULLIF(a.client_id, 0) AS cid, "
            + "COALESCE(NULLIF(TRIM(a.client_name), ''), "
            + "NULLIF(TRIM(COALESCE(c.first_name, '') || ' ' || COALESCE(c.last_name, '')), '')) AS cname, "
            + "COALESCE(NULLIF(TRIM(a.client_phone), ''), NULLIF(TRIM(c.phone), '')) AS cphone, "
            + "COALESCE(NULLIF(TRIM(a.client_email), ''), NULLIF(TRIM(c.email), '')) AS cemail "
            + "FROM appointments a LEFT JOIN clients c ON c.id = a.client_id AND c.business_id = a.business_id "
            + "WHERE a.business_id = ?), "
            + "keyed AS (SELECT p.*, COALESCE('c:' || p.cid::text, 'e:' || LOWER(p.cemail), 'p:' || p.cphone, "
            + "'n:' || LOWER(COALESCE(p.cname, ''))) AS ck, (p.appointment_date + p.start_time) AS at "
            + "FROM appts p WHERE p.cid IS NOT NULL OR p.cname IS NOT NULL OR p.cemail IS NOT NULL "
            + "OR p.cphone IS NOT NULL) ";

    /**
     * One page of the salon's clients with everything the list shows, aggregated over ALL
     * their bookings at this salon (the hub used to work the insights out in the browser from
     * the last 500 bookings, which was wrong for any busy salon). Parameters: business id x2,
     * salon-local now x3, business id x2, limit, offset.
     */
    private static final String LIST_SQL =
            // Every key the salon's bookings carry, computed once (one regexp per booking),
            // for the "client record without bookings" anti-joins at the bottom (SRE 2026-11-15:
            // was a clients x bookings correlated scan).
            "WITH booked AS MATERIALIZED (SELECT client_id, LOWER(TRIM(client_email)) AS email, "
            + "regexp_replace(COALESCE(client_phone, ''), '[^0-9]', '', 'g') AS phone "
            + "FROM appointments WHERE business_id = ?), "
            + KEYED_CTES + ", "
            // What the till actually took for the visit (after a discount), not the list price.
            + "paid AS (SELECT s.appointment_id, SUM(s.total - COALESCE(s.tip_amount, 0)) AS amount "
            + "FROM sales s WHERE s.appointment_id IN (SELECT id FROM keyed) GROUP BY s.appointment_id), "
            // Latest row per client wins, so the name and phone shown are the current ones.
            + "latest AS (SELECT DISTINCT ON (ck) ck, cid, cname, cphone, cemail FROM keyed "
            + "ORDER BY ck, appointment_date DESC, start_time DESC), "
            + "upcoming AS (SELECT DISTINCT ON (k.ck) k.ck, k.appointment_date AS next_visit_date, "
            + "k.start_time AS next_visit_time, k.service_name AS next_service, st.name AS next_master "
            + "FROM keyed k LEFT JOIN staff st ON st.id = k.staff_id "
            + "WHERE k.status <> 'CANCELLED' AND k.at >= ? ORDER BY k.ck, k.at), "
            + "stats AS (SELECT k.ck, "
            // #36: total_spent/total_visits are revenue metrics — count only money actually
            // collected (COMPLETED), not no-shows or cancelled bookings that never happened.
            + "COUNT(*) FILTER (WHERE k.status = 'COMPLETED') AS total_visits, "
            + "SUM(COALESCE(pd.amount, k.price)) FILTER (WHERE k.status = 'COMPLETED') AS total_spent, "
            // A visit that has happened: a future booking is not the client's last visit.
            + "MAX(k.appointment_date) FILTER (WHERE k.status NOT IN ('CANCELLED', 'NO_SHOW') "
            + "AND k.appointment_date <= CURRENT_DATE) AS last_visit_date, "
            + "COUNT(*) FILTER (WHERE k.status = 'PENDING') AS pending_appointments, "
            + "COUNT(*) FILTER (WHERE k.status = 'CONFIRMED') AS confirmed_appointments, "
            + "COUNT(*) FILTER (WHERE k.status = 'COMPLETED') AS completed_appointments, "
            + "COUNT(*) FILTER (WHERE k.status = 'CANCELLED') AS cancelled_appointments, "
            // #36: the one status a salon most needs to see.
            + "COUNT(*) FILTER (WHERE k.status = 'NO_SHOW') AS no_show_appointments, "
            + "COUNT(*) AS booking_count, "
            + "COUNT(*) FILTER (WHERE k.status <> 'CANCELLED') AS live_booking_count, "
            + "COUNT(*) FILTER (WHERE k.at < ? AND k.status NOT IN ('CANCELLED', 'NO_SHOW')) AS past_visits, "
            + "MAX(k.appointment_date) FILTER (WHERE k.at < ?) AS last_booking_date, "
            + "MIN(k.appointment_date) AS first_booking_date, "
            + "AVG(k.price) FILTER (WHERE k.status <> 'CANCELLED' AND k.price > 0) AS avg_price, "
            + "mode() WITHIN GROUP (ORDER BY k.service_name) "
            + "FILTER (WHERE k.status <> 'CANCELLED' AND k.service_name IS NOT NULL) AS favourite_service, "
            + "mode() WITHIN GROUP (ORDER BY st.name) "
            + "FILTER (WHERE k.status <> 'CANCELLED' AND st.name IS NOT NULL) AS favourite_master "
            + "FROM keyed k LEFT JOIN paid pd ON pd.appointment_id = k.id "
            + "LEFT JOIN staff st ON st.id = k.staff_id GROUP BY k.ck) "
            + "SELECT * FROM ("
            + "SELECT COALESCE(l.cid, 0) AS client_id, l.cname AS client_name, l.cphone AS client_phone, "
            + "l.cemail AS client_email, ?::bigint AS business_id, l.ck AS client_key, "
            + "s.total_visits, s.total_spent, s.last_visit_date, s.pending_appointments, s.confirmed_appointments, "
            + "s.completed_appointments, s.cancelled_appointments, s.no_show_appointments, s.booking_count, "
            + "s.live_booking_count, s.past_visits, s.last_booking_date, s.first_booking_date, s.avg_price, "
            + "s.favourite_service, s.favourite_master, "
            + "up.next_visit_date, up.next_visit_time, up.next_service, up.next_master "
            + "FROM latest l JOIN stats s ON s.ck = l.ck LEFT JOIN upcoming up ON up.ck = l.ck "
            // The business's own client records (added by hand, or imported) that have no
            // booking yet: without them a manually created client never showed up in the list.
            // A record is "booked" when an appointment references its id, or carries the same
            // normalised email / phone. Zero stats, same column shape as the rows above.
            + "UNION ALL "
            + "SELECT c.id AS client_id, TRIM(c.first_name || ' ' || COALESCE(c.last_name, '')) AS client_name, "
            + "c.phone AS client_phone, c.email AS client_email, c.business_id::bigint AS business_id, "
            + "'c:' || c.id AS client_key, "
            + "0::bigint, NULL::numeric, NULL::date, 0::bigint, 0::bigint, 0::bigint, 0::bigint, 0::bigint, "
            + "0::bigint, 0::bigint, 0::bigint, NULL::date, NULL::date, NULL::numeric, NULL::text, NULL::text, "
            + "NULL::date, NULL::time, NULL::text, NULL::text "
            + "FROM clients c WHERE c.business_id = ? AND COALESCE(c.status, 'ACTIVE') <> 'DELETED' "
            + "AND NOT EXISTS (SELECT 1 FROM booked b WHERE b.client_id = c.id) "
            + "AND NOT (NULLIF(TRIM(c.email), '') IS NOT NULL "
            + "AND EXISTS (SELECT 1 FROM booked b WHERE b.email = LOWER(TRIM(c.email)))) "
            + "AND NOT (NULLIF(regexp_replace(COALESCE(c.phone, ''), '[^0-9]', '', 'g'), '') IS NOT NULL "
            + "AND EXISTS (SELECT 1 FROM booked b WHERE b.phone = regexp_replace(c.phone, '[^0-9]', '', 'g'))) "
            + ") u ORDER BY (COALESCE(client_name, '') = ''), LOWER(COALESCE(client_name, '')), client_email, client_key "
            + "LIMIT ? OFFSET ?";   // #157

    /** One client's bookings at this salon by the list's client key (walk-ins have no record id). */
    private static final String VISITS_BY_KEY_SQL =
            "WITH " + KEYED_CTES
            + "SELECT k.public_id AS id, k.appointment_date, k.start_time, k.end_time, k.status, k.payment_status, "
            + "k.price, k.notes, COALESCE(sv.name, k.service_name) AS service_name, st.name AS staff_name "
            + "FROM keyed k LEFT JOIN services sv ON sv.id = k.service_id LEFT JOIN staff st ON st.id = k.staff_id "
            + "WHERE k.ck = ? ORDER BY k.appointment_date DESC, k.start_time DESC LIMIT 200";

    /** Every distinct client seen in this business's appointment history, with visit stats. */
    public List<Map<String, Object>> listForBusiness(long businessId, com.booksy.platform.web.PageBounds page) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now(zoneOf(businessId)));
        List<Map<String, Object>> out = new ArrayList<>();
        // VIP flag (V171) so the mobile calendar can mark VIP clients without one request per booking.
        java.util.Set<Long> vips = new java.util.HashSet<>(
                jdbc.queryForList("SELECT id FROM clients WHERE business_id = ? AND vip", Long.class, businessId));
        for (Map<String, Object> row : jdbc.queryForList(LIST_SQL, businessId, businessId, now, now, now,
                businessId, businessId, page.limit(), page.offset())) {
            // Contract: every row is a client record with an id (V155 links every booking to one).
            // A row without one has no public id to send — the hub calendar crashed on "id": null.
            if (!(row.get("client_id") instanceof Number n) || n.longValue() <= 0) {
                log.warn("client list of business {}: booking key {} has no client record, skipped",
                        businessId, row.get("client_key"));
                continue;
            }
            Map<String, Object> dto = toDto(row, businessId);
            dto.put("vip", vips.contains(n.longValue()));
            out.add(dto);
        }
        return out;
    }

    /** Bookings of the client the list calls {@code clientKey}, newest first (at most 200). */
    public List<Map<String, Object>> visitsByKey(long businessId, String clientKey) {
        return jdbc.queryForList(VISITS_BY_KEY_SQL, businessId, clientKey);
    }

    /** "Now" on the salon's wall clock: booking dates and times are stored in salon-local time. */
    private ZoneId zoneOf(long businessId) {
        try {
            List<String> tz = jdbc.queryForList("SELECT timezone FROM businesses WHERE id = ?", String.class, businessId);
            if (!tz.isEmpty() && tz.get(0) != null && !tz.get(0).isBlank()) return ZoneId.of(tz.get(0));
        } catch (RuntimeException e) {
            // unknown zone id or no row: fall through
        }
        return ZoneId.of("UTC");
    }

    /** Map one appointment-derived row to the camelCase client shape the dashboards expect. */
    public Map<String, Object> toDto(Map<String, Object> row, long defaultBusinessId) {
        Object rawName = row.get("client_name");
        String fullName = rawName != null ? rawName.toString().trim() : "";
        String[] parts = fullName.split("\\s+", 2);

        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", row.getOrDefault("client_id", 0));
        dto.put("businessId", row.getOrDefault("business_id", defaultBusinessId));
        dto.put("firstName", parts.length > 0 ? parts[0] : fullName);
        dto.put("lastName", parts.length > 1 ? parts[1] : null);
        dto.put("email", row.get("client_email"));
        dto.put("phone", row.get("client_phone"));
        dto.put("birthday", null);
        dto.put("gender", null);
        dto.put("address", null);
        dto.put("city", null);
        dto.put("state", null);
        dto.put("zipCode", null);
        dto.put("country", null);
        dto.put("notes", null);
        dto.put("avatarUrl", null);
        dto.put("preferredLanguage", null);
        dto.put("preferredContactMethod", null);
        dto.put("status", "ACTIVE");
        dto.put("allowMarketingEmails", null);
        dto.put("allowSmsNotifications", null);
        dto.put("createdAt", null);
        dto.put("updatedAt", null);
        dto.put("totalVisits", row.getOrDefault("total_visits", 0));
        dto.put("totalSpent", row.getOrDefault("total_spent", null));
        Object lastVisit = row.get("last_visit_date");
        dto.put("lastVisitDate", lastVisit != null ? lastVisit.toString() : null);
        dto.put("pendingAppointments", row.getOrDefault("pending_appointments", 0));
        dto.put("confirmedAppointments", row.getOrDefault("confirmed_appointments", 0));
        dto.put("completedAppointments", row.getOrDefault("completed_appointments", 0));
        dto.put("cancelledAppointments", row.getOrDefault("cancelled_appointments", 0));
        dto.put("noShowAppointments", row.getOrDefault("no_show_appointments", 0));
        // Insights over all of the client's bookings at this salon (list rows only; additive).
        if (row.containsKey("client_key")) {
            dto.put("clientKey", row.get("client_key"));
            dto.put("bookingCount", row.getOrDefault("booking_count", 0));
            dto.put("liveBookingCount", row.getOrDefault("live_booking_count", 0));
            dto.put("pastVisits", row.getOrDefault("past_visits", 0));
            dto.put("lastBookingDate", str(row.get("last_booking_date")));
            dto.put("firstBookingDate", str(row.get("first_booking_date")));
            dto.put("avgPrice", row.get("avg_price"));
            dto.put("favouriteService", row.get("favourite_service"));
            dto.put("favouriteMaster", row.get("favourite_master"));
            dto.put("nextVisitDate", str(row.get("next_visit_date")));
            String nt = str(row.get("next_visit_time"));
            dto.put("nextVisitTime", nt != null && nt.length() >= 5 ? nt.substring(0, 5) : nt);
            dto.put("nextServiceName", row.get("next_service"));
            dto.put("nextStaffName", row.get("next_master"));
        }
        return dto;
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}

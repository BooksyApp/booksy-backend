package com.booksy.platform.analytics.v2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one place where the analytics terms are defined (booqi analytics catalogue, "definitions to fix once").
 * Every v2 endpoint takes its SQL fragments and its {@code definition} text from here, so "live salon",
 * "online booking" and "active customer" can never mean two things on two pages.
 *
 * <p>Catalogue wording (Azerbaijani) is quoted in each Javadoc; the English text is what the endpoints return.
 * Time: Asia/Baku days, ISO weeks (Mon-Sun), AZN. Test exclusion: {@code businesses.is_test}, {@code users.is_test},
 * {@code origin='TEST'}, {@code @booqi.test} e-mails (default on).
 */
public final class AnalyticsDefinitions {

    private AnalyticsDefinitions() {}

    /**
     * Onlayn rezerv: {@code booking_source IN (web_marketplace, web_link, qr, widget, app_ios, app_android, kohne 'web')};
     * hub/admin/api = "salon daxil etdi" and never part of the north star.
     */
    public static final String ONLINE_SOURCES = "('web', 'web_marketplace', 'web_link', 'qr', 'widget', 'app_ios', 'app_android')";

    /** Bookings entered by the salon itself (calendar use). */
    public static final String SALON_ENTERED_SOURCES = "('hub', 'admin', 'api')";

    /** Visit time is already over (Baku wall clock). */
    public static final String PAST = "((a.appointment_date + a.end_time) < (NOW() AT TIME ZONE 'Asia/Baku'))";

    /**
     * Bash tutmush rezerv: COMPLETED + vaxti kechmish CONFIRMED (NO_SHOW/CANCELLED istisna). Salons rarely close
     * the status, so this is "probably completed".
     */
    public static final String COMPLETED_PROBABLE = "(a.status = 'COMPLETED' OR (a.status = 'CONFIRMED' AND " + PAST + "))";

    /** A past visit that took place or was a no-show (cancelled bookings are not part of the denominator). */
    public static final String PAST_VISIT = "(a.status IN ('COMPLETED', 'CONFIRMED', 'NO_SHOW') AND " + PAST + ")";

    /** Booking made (created_at is UTC wall time) as a Baku date. */
    public static String createdDay(String alias) {
        return "((" + alias + ".created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')::date";
    }

    /** Booking made as a Baku local timestamp. */
    public static String createdLocal(String alias) {
        return "((" + alias + ".created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Asia/Baku')";
    }

    /**
     * Real data only: the booking belongs to a non-test salon and its e-mail is not a test address. Expects aliases
     * {@code a} (appointments) and {@code b} (businesses).
     */
    public static String realBooking(boolean includeTest) {
        return includeTest ? "TRUE" : "(NOT COALESCE(b.is_test, FALSE) AND lower(COALESCE(a.client_email, '')) NOT LIKE '%@booqi.test')";
    }

    public static String scope(boolean onlineOnly) {
        return onlineOnly ? "a.booking_source IN " + ONLINE_SOURCES : "TRUE";
    }

    /** Test customers are out unless asked for (match by e-mail). {@code emailExpr} is lower-cased e-mail SQL. */
    public static String realCustomerEmail(String emailExpr, boolean includeTest) {
        return includeTest ? "TRUE" : "(" + emailExpr + " NOT LIKE '%@booqi.test' AND NOT EXISTS (SELECT 1 FROM users tu WHERE lower(tu.email) = "
                + emailExpr + " AND COALESCE(tu.is_test, FALSE)))";
    }

    /** A customer account: role CUSTOMER, real, not deleted. Expects alias {@code u}. */
    public static String customerUser(boolean includeTest) {
        return "u.role = 'CUSTOMER' AND u.deleted_at IS NULL" + (includeTest ? "" : " AND NOT COALESCE(u.is_test, FALSE) AND lower(u.email) NOT LIKE '%@booqi.test'");
    }

    /**
     * Canli salon: approved, not suspended, not a test salon, and none of the readiness steps missing (a category, a visible
     * active service, an active visible team member, working hours, online booking switched on). Same rules as
     * {@code SalonReadiness} and {@code /analytics/salons.live}. Expects alias {@code b}.
     */
    public static String liveSalon(boolean includeTest) {
        return "b.approval_status = 'APPROVED' AND b.suspended_at IS NULL" + (includeTest ? "" : " AND NOT COALESCE(b.is_test, FALSE)")
                + " AND COALESCE(b.online_booking_enabled, FALSE)"
                + " AND EXISTS (SELECT 1 FROM business_category_links l WHERE l.business_id = b.id)"
                + " AND EXISTS (SELECT 1 FROM services s WHERE s.business_id = b.id AND s.is_active AND COALESCE(s.is_visible, TRUE))"
                + " AND EXISTS (SELECT 1 FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible)"
                + " AND EXISTS (SELECT 1 FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled)";
    }

    /** Approved, not suspended, real salon (the supply base). Expects alias {@code b}. */
    public static String approvedSalon(boolean includeTest) {
        return "b.approval_status = 'APPROVED' AND b.suspended_at IS NULL" + (includeTest ? "" : " AND NOT COALESCE(b.is_test, FALSE)");
    }

    /** Minutes of free time a live salon needs in the horizon to count as bookable (48 h liquidity uses the same bar). */
    public static final int MIN_FREE_MINUTES = 30;
    /** Bookable horizon in days (today included). */
    public static final int BOOKABLE_DAYS = 14;
    public static final int LIQUIDITY_DAYS = 2;

    public record Def(String key, String label, String definition) {}

    public static final String VISITOR = "Visitor: a unique anon_id that sent at least one event in the window, origin<>'TEST'. Web and app are counted separately; the total is 'devices', not people.";
    public static final String NEW_RETURNING = "New customer = first online booking ever created in the window; returning = had an earlier online booking.";
    public static final String ACTIVE_CUSTOMER = "Active customer (transactional): a real customer who created an online booking, cancelled a booking or wrote a review in the period (customer identity = lower(e-mail)). WAU = trailing 7 days, MAU = trailing 30 days, ending on the day shown. Opening the app is not measured yet.";
    public static final String LIVE_SALON = "Live salon: approved, not suspended, not a test salon and none of the readiness steps missing (a category, a visible active service, an active visible team member, working hours, online booking on). Same rule as /analytics/salons.live.";
    public static final String BOOKABLE_SALON = "Bookable salon: a live salon with at least " + MIN_FREE_MINUTES + " free minutes in the next " + BOOKABLE_DAYS
            + " days (scheduled working-hours minutes of active staff minus booked minutes; breaks and partial time off are not modelled).";
    public static final String ACTIVE_SALON = "Active salon: a currently live salon that received at least one online booking (not cancelled) in the period. WAU/MAU = trailing 7/30 days. Tool use (hub logins) is a separate metric.";
    public static final String ONLINE_BOOKING = "Booking (real, customer-made): an appointment of a non-test salon with booking_source in (web, web_marketplace, web_link, qr, widget, app_ios, app_android) and a non-test e-mail. hub/admin/api = salon-entered, never part of the north star.";
    public static final String COMPLETED_BOOKING = "Completed booking (probable): status COMPLETED, or CONFIRMED whose visit time has passed. NO_SHOW and CANCELLED are excluded. Salons rarely close the status, so the UI should say 'probably completed'.";
    public static final String GMV = "Booking GMV: sum of the price (AZN) of completed (probable) bookings by visit date, even when the payment did not go through booqi. Paid GMV (settlement_items.gross_amount) is separate and never added to it.";
    public static final String TAKE_RATE = "Take rate: commission / paid GMV over the same window and currency (settlement_items). Booking GMV is never the denominator.";
    public static final String RETENTION = "Customer retention: cohort = ISO week of the first online booking (or of signup when basis=signup). Retained in week k = created a new online booking in the ISO week k weeks after the cohort week. Cells of cohorts smaller than 5 are hidden; weeks not fully elapsed are not mature.";

    public static List<Def> all() {
        List<Def> l = new ArrayList<>();
        l.add(new Def("visitor", "Visitor", VISITOR));
        l.add(new Def("newReturning", "New / returning customer", NEW_RETURNING));
        l.add(new Def("activeCustomer", "Active customer (7d / 30d)", ACTIVE_CUSTOMER));
        l.add(new Def("liveSalon", "Live salon", LIVE_SALON));
        l.add(new Def("bookableSalon", "Bookable salon", BOOKABLE_SALON));
        l.add(new Def("activeSalon", "Active salon", ACTIVE_SALON));
        l.add(new Def("onlineBooking", "Booking (real, customer-made)", ONLINE_BOOKING));
        l.add(new Def("completedBooking", "Completed booking", COMPLETED_BOOKING));
        l.add(new Def("gmv", "GMV", GMV));
        l.add(new Def("takeRate", "Take rate", TAKE_RATE));
        l.add(new Def("retention", "Retention windows", RETENTION));
        return l;
    }

    public static Map<String, Object> asData() {
        List<Map<String, Object>> items = new ArrayList<>();
        for (Def d : all()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", d.key());
            m.put("label", d.label());
            m.put("definition", d.definition());
            items.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        return out;
    }
}

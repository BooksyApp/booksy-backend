package com.booksy.platform.readiness;

import java.util.ArrayList;
import java.util.List;

/**
 * What a salon still needs before a customer can book it. One rule set, used by the admin
 * Activation page and by the salon-hub "not visible to customers yet" banner, so the two
 * can never disagree about whether a salon is live.
 */
public final class SalonReadiness {

    public static final String CATEGORY = "category";
    public static final String SERVICES = "services";
    public static final String STAFF = "staff";
    public static final String HOURS = "hours";
    public static final String ONLINE_BOOKING = "onlineBooking";

    private SalonReadiness() {}

    /** Required steps still missing, in the order a salon should fix them. Empty = bookable. */
    public static List<String> missingRequired(long services, long staff, long hours,
                                               boolean onlineBookingEnabled, String category) {
        List<String> missing = new ArrayList<>();
        if (category == null || category.isBlank()) missing.add(CATEGORY);
        if (services == 0) missing.add(SERVICES);
        if (staff == 0) missing.add(STAFF);
        if (hours == 0) missing.add(HOURS);
        if (!onlineBookingEnabled) missing.add(ONLINE_BOOKING);
        return missing;
    }
}

package com.booksy.platform.security;

import java.util.List;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.lang.Nullable;

import com.booksy.subscription.api.PlanAccessApi;

/**
 * Which writes need which plan feature. The rules are code (they are about URL shapes); which
 * PLAN unlocks a feature is data ({@code plan_features}), so the COO can move a feature
 * between Pro and Studio without a release.
 *
 * <p>Only writes are gated, and only add-on features: reading what a salon already has,
 * the calendar, bookings, clients, the till and reports stay open on every plan.
 */
final class PlanGate {

    private PlanGate() {}

    /** Why a request is refused, and what to upgrade to. */
    record Denial(String feature, @Nullable String requiredPlan, String message) {}

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private record Rule(Pattern path, String feature) {}

    private static Rule r(String regex, String feature) {
        return new Rule(Pattern.compile(regex), feature);
    }

    /** Applied to POST / PUT / PATCH / DELETE only. */
    private static final List<Rule> WRITE_RULES = List.of(
            r("^/api/(marketing|promo-codes)(/.*)?$", "campaigns"),
            r("^/api/businesses/\\d+/offers(/.*)?$", "campaigns"),
            r("^/api/loyalty(/.*)?$", "loyalty"),
            r("^/api/businesses/\\d+/(loyalty-cards|loyalty-settings|loyalty-card)(/.*)?$", "loyalty"),
            r("^/api/gift-cards(/.*)?$", "gift_cards"),
            r("^/api/businesses/\\d+/cash-drawer(/.*)?$", "pos"),
            r("^/api/businesses/\\d+/roles(/.*)?$", "roles"),
            r("^/api/staff/\\d+/role$", "roles"));

    private static final Pattern STAFF_CREATE = Pattern.compile("^/api/staff(/business/\\d+)?$");
    private static final Pattern BUSINESS_SETTINGS = Pattern.compile("^/api/businesses/\\d+(/settings)?$");

    @Nullable static Denial denial(PlanAccessApi plans, long businessId, String method, String path, @Nullable byte[] body,
                         java.util.function.IntSupplier activeStaff) {
        boolean read = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method);
        if (read) return null;

        for (Rule rule : WRITE_RULES) {
            if (rule.path().matcher(path).matches()) return featureDenial(plans, businessId, rule.feature());
        }
        // Deposits: only switching one ON is gated; saving a salon with no deposit is not.
        if (("PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method))
                && BUSINESS_SETTINGS.matcher(path).matches() && positive(body, "depositPercent")) {
            return featureDenial(plans, businessId, "deposits");
        }
        // The staff cap is a limit on adding people, never on the ones already there.
        if ("POST".equalsIgnoreCase(method) && STAFF_CREATE.matcher(path).matches()) {
            int cap = plans.maxStaff(businessId);
            if (activeStaff.getAsInt() >= cap) {
                String plan = plans.effectivePlan(businessId);
                return new Denial("max_staff", null, "Your " + plan.substring(0, 1).toUpperCase() + plan.substring(1)
                        + " plan includes " + cap + " team member" + (cap == 1 ? "" : "s")
                        + ". Upgrade to add more.");
            }
        }
        return null;
    }

    @Nullable private static Denial featureDenial(PlanAccessApi plans, long businessId, String feature) {
        if (plans.hasFeature(businessId, feature)) return null;
        String required = plans.requiredPlan(feature);
        String name = required == null ? "a higher" : required.substring(0, 1).toUpperCase() + required.substring(1);
        return new Denial(feature, required, "This is part of the " + name + " plan. Upgrade to use it.");
    }

    private static boolean positive(@Nullable byte[] body, String field) {
        if (body == null) return false;
        try {
            JsonNode n = MAPPER.readTree(body).get(field);
            return n != null && n.isNumber() && n.asDouble() > 0;
        } catch (Exception e) {
            return false;
        }
    }
}

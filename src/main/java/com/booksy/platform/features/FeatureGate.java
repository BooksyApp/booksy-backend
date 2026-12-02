package com.booksy.platform.features;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.booksy.platform.admin.FeatureFlagService;
import com.booksy.platform.web.CodedStatusException;

/**
 * Server-side half of the admin's feature switches (table {@code feature_flags}).
 *
 * <p>The clients read the same flags from GET /api/public/platform and show a switched-off
 * feature as "Tezliklə"; this makes the endpoints agree, so an old build (or a direct call)
 * gets 403 {@code FEATURE_DISABLED} with the flag's key instead of a working feature.
 *
 * <p>Only an explicit "off" closes a door. A key with no row at all keeps today's behaviour,
 * so adding a gate never switches a feature off by itself.
 *
 * <p>Policy (founder, 2026-12-02 "hide at the root"): while a flag is off, every salon-side
 * endpoint of that feature answers 403, and public/customer LISTINGS simply omit the feature's
 * content (empty list / enabled=false) so an old client has nothing to draw. The only doors left
 * open are the exits for value a customer already holds: redeeming or looking up a sold gift
 * card, cancelling a membership, leaving a waitlist, cancelling a recurring series.
 */
@Component
public class FeatureGate {

    public static final String FEATURE_DISABLED = "FEATURE_DISABLED";

    private final FeatureFlagService flags;

    public FeatureGate(FeatureFlagService flags) {
        this.flags = flags;
    }

    /** True when an admin switched {@code key} off for this salon (or globally when businessId is null). */
    public boolean isOff(String key, Long businessId) {
        Map<String, Object> d = flags.resolve(key, businessId);
        return !"default".equals(d.get("decidedBy")) && !Boolean.TRUE.equals(d.get("enabled"));
    }

    /** Null-safe "off" for controllers whose gate is optional (unit tests build them without one). */
    public static boolean off(FeatureGate gate, String key, Long businessId) {
        return gate != null && gate.isOff(key, businessId);
    }

    /** 403 + {@code FEATURE_DISABLED} + {@code flag} while {@code key} is switched off. */
    public void require(String key, Long businessId) {
        if (isOff(key, businessId)) throw disabled(key);
    }

    public static CodedStatusException disabled(String key) {
        return new CodedStatusException(HttpStatus.FORBIDDEN, "Bu funksiya hələ aktiv deyil", FEATURE_DISABLED,
                Map.of("flag", key));
    }
}

package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.MembershipService;
import com.booksy.growth.service.PackageService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * What a salon sells over the counter, for its public page: membership plans and prepaid
 * packages. Read-only and anonymous; there is no online purchase (online payments are off), the
 * customer buys at the salon.
 */
@RestController
public class PublicPassesController {

    /** Admin switches (feature_flags): switched off = 403 FEATURE_DISABLED; the clients hide the feature. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final MembershipService memberships;
    private final PackageService packages;

    public PublicPassesController(MembershipService memberships, PackageService packages) {
        this.memberships = memberships;
        this.packages = packages;
    }

    @GrowthIdsOut.Out(PublicIdKind.MEMBERSHIP)
    @GetMapping("/api/public/studios/{studioId}/memberships")
    public List<Map<String, Object>> memberships(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId) {
        if (com.booksy.platform.features.FeatureGate.off(features, "memberships", studioId)) return List.of();
        return memberships.publicList(studioId);
    }

    @GrowthIdsOut.Out(PublicIdKind.SERVICE_PACKAGE)
    @GetMapping("/api/public/studios/{studioId}/prepaid-packages")
    public List<Map<String, Object>> packages(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId) {
        if (com.booksy.platform.features.FeatureGate.off(features, "packages", studioId)) return List.of();
        return packages.publicList(studioId);
    }
}

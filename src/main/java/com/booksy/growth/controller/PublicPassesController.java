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

    private final MembershipService memberships;
    private final PackageService packages;

    public PublicPassesController(MembershipService memberships, PackageService packages) {
        this.memberships = memberships;
        this.packages = packages;
    }

    @GrowthIdsOut.Out(PublicIdKind.MEMBERSHIP)
    @GetMapping("/api/public/studios/{studioId}/memberships")
    public List<Map<String, Object>> memberships(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId) {
        return memberships.publicList(studioId);
    }

    @GrowthIdsOut.Out(PublicIdKind.SERVICE_PACKAGE)
    @GetMapping("/api/public/studios/{studioId}/prepaid-packages")
    public List<Map<String, Object>> packages(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId) {
        return packages.publicList(studioId);
    }
}

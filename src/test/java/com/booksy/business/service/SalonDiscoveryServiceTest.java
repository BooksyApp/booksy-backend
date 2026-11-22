package com.booksy.business.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.booksy.business.dto.PublicStudioDto;

class SalonDiscoveryServiceTest {

    private static PublicStudioDto studio(long id, String category, int weekly) {
        return new PublicStudioDto(id, "s" + id, null, null, null, null, false, false, null, null, 0, null, 0, category,
                true, false, false, null, null, "AZN", null, null, null, null, null, null, null, null, false, null,
                null, null, null, java.util.List.of(), java.util.List.of(), weekly);
    }

    @Test
    void familiarCategoryBeatsBusierOne() {
        Map<String, Integer> cats = Map.of("hairsalon", 3);
        int hair = SalonDiscoveryService.score(studio(1, "Hair Salon", 2), cats, Set.of());
        int nails = SalonDiscoveryService.score(studio(2, "Nails", 40), cats, Set.of());
        assertTrue(hair > nails);
    }

    @Test
    void alreadyVisitedSalonRanksBelowNewOne() {
        Map<String, Integer> cats = Map.of("hairsalon", 3);
        int seen = SalonDiscoveryService.score(studio(1, "Hair Salon", 10), cats, Set.of(1L));
        int fresh = SalonDiscoveryService.score(studio(2, "Hair Salon", 10), cats, Set.of());
        assertTrue(fresh > seen);
    }

    @Test
    void serviceImageFallsBackToLookThenNull() {
        UUID up = UUID.randomUUID();
        assertEquals("http://x/y.jpg", PublicStudioService.serviceImage("http://x/y.jpg", up));
        assertTrue(PublicStudioService.serviceImage(null, up).contains(up.toString()));
        assertNull(PublicStudioService.serviceImage(" ", null));
    }

    @Test
    void listedRuleHidesQaSalons() {
        assertTrue(SalonDiscoveryService.LISTED.contains("NOT LIKE 'QA %'"));
        assertTrue(PublicStudioService.LISTED_SALON.contains("NOT LIKE 'QA %'"));
    }

    @Test
    void campaignsRejectsUnknownKind() {
        var svc = new SalonDiscoveryService(null, null, null);
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> svc.campaigns("nope", null));
    }
}

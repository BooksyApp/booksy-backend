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
                null, null, null, java.util.List.of(), java.util.List.of(), weekly, java.util.List.of());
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

    private static PublicStudioDto shown(String name, boolean photos, int reviews) {
        PublicStudioDto d = org.mockito.Mockito.mock(PublicStudioDto.class);
        org.mockito.Mockito.when(d.name()).thenReturn(name);
        org.mockito.Mockito.when(d.coverImageUrl()).thenReturn(photos ? "/c.jpg" : null);
        org.mockito.Mockito.when(d.photos()).thenReturn(photos ? java.util.List.of("/p.jpg") : java.util.List.of());
        org.mockito.Mockito.when(d.reviewCount()).thenReturn(reviews);
        org.mockito.Mockito.when(d.ratingAverage()).thenReturn(null);
        return d;
    }

    /** M-06: a bookable salon without a cover photo is listed, after the salons that have photos. */
    @Test
    void showcaseListsSalonsWithoutPhotosAfterTheOnesWithPhotos() {
        PublicStudioService studios = org.mockito.Mockito.mock(PublicStudioService.class);
        var all = java.util.List.of(shown("new", false, 0), shown("old-reviewed", false, 5), shown("photos", true, 1));
        org.mockito.Mockito.when(studios.listStudios("", null, null, null, null, null)).thenReturn(all);
        var svc = new SalonDiscoveryService(null, null, studios);
        var out = svc.showcase(null);
        assertEquals(3, out.size());
        assertEquals("photos", out.get(0).name());
        assertEquals("old-reviewed", out.get(1).name());
        assertEquals("new", out.get(2).name());
    }
}

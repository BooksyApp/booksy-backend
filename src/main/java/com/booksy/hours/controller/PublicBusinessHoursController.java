package com.booksy.hours.controller;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.hours.dto.BusinessHoursItemDto;
import com.booksy.hours.service.BusinessHoursService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #493: customer-app has always called {@code /api/public/studios/{id}/business-hours}
 * (api.ts:509) and nothing was mapped there, so it answered 500 and the salon profile
 * never showed opening hours. A customer needs them before picking a slot.
 *
 * Deliberately lives in the hours module rather than beside PublicStudioController: the
 * data is owned here, so exposing it here needs no cross-module hop and no new entry on
 * {@link com.booksy.hours.api.BusinessHoursApi}. The path prefix is already public
 * (PublicRoutes matches everything under /api/public/studios/).
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS_HOURS)
@RestController
@RequestMapping("/api/public/studios/{studioId}/business-hours")
@RequiredArgsConstructor
public class PublicBusinessHoursController {

    private final BusinessHoursService businessHours;

    /**
     * The studio's weekly opening hours. An empty list means the studio has configured
     * none — which is also why its calendar can come back empty (see #491).
     */
    @GetMapping
    public List<BusinessHoursItemDto> weeklyHours(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long studioId) {
        return businessHours.getByBusiness(studioId);
    }
}

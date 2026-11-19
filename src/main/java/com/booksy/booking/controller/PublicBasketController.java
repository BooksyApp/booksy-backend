package com.booksy.booking.controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.dto.BasketRequests;
import com.booksy.booking.service.BasketPlanner;
import com.booksy.booking.service.BasketSearchService;
import com.booksy.booking.service.ClientService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** One combined time search for several services, each with its own master or "any". */
@com.booksy.platform.ids.api.IdsOut(PublicIdKind.BUSINESS)
@RestController
@RequiredArgsConstructor
public class PublicBasketController {

    private final BasketSearchService search;
    private final ClientService clientService;

    @PostMapping("/api/public/studios/{studioId}/basket/slots")
    public Map<String, Object> slots(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @RequestBody @Valid BasketRequests.Slots body,
            Authentication auth) {
        boolean vip = auth != null && auth.isAuthenticated() && clientService.isVipClient(studioId, auth.getName());
        List<BasketPlanner.Item> items = body.items().stream()
                .map(i -> new BasketPlanner.Item(i.serviceId(),
                        i.staffId() == null || i.staffId() <= 0 ? null : i.staffId().longValue()))
                .toList();
        return search.slots(studioId, com.booksy.util.TimeParsing.parseDate(body.date(), "date"), items,
                body.holderKey(), vip);
    }
}

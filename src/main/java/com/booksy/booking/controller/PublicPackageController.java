package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.ClientService;
import com.booksy.booking.service.PackagePlanner;
import com.booksy.booking.service.PeakPricing;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W3-01: the slot picker's side of package services. A start time comes back only when every
 * step, for every person, has a specialist free; the booking endpoint plans again on the server.
 * The salon and service ids in the path are public UUIDs; the answer carries none.
 */
@RestController
@RequiredArgsConstructor
public class PublicPackageController {

    private final PackagePlanner planner;
    private final ClientService clientService;
    private final JdbcTemplate jdbc;

    /** Start times (HH:mm) for a package on one date and party size, with the total length and price. */
    @GetMapping("/api/public/studios/{studioId}/packages/{serviceId}/slots")
    public Map<String, Object> slots(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId,
            @RequestParam String date,
            @RequestParam(defaultValue = "1") int partySize,
            @RequestParam(required = false) String holderKey,
            Authentication auth) {
        PackagePlanner.Def def = planner.load(studioId, serviceId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Not a package"));
        LocalDate day = LocalDate.parse(date);
        boolean vip = auth != null && auth.isAuthenticated() && clientService.isVipClient(studioId, auth.getName());
        List<String> slots = planner.slots(def, day, partySize, holderKey, vip);
        BigDecimal listTotal = PackagePlanner.listTotal(def, partySize);
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        for (String hhmm : slots) {
            BigDecimal pct = PeakPricing.percentAt(jdbc, studioId, serviceId,
                    LocalDateTime.of(day, java.time.LocalTime.parse(hhmm)));
            if (pct != null) prices.put(hhmm, PeakPricing.surcharge(listTotal, pct));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("date", day.toString());
        out.put("partySize", partySize);
        out.put("maxPartySize", def.maxParty());
        out.put("durationMinutes", def.totalMinutes());
        out.put("availableSlots", slots);
        out.put("price", listTotal);
        out.put("slotPrices", prices);   // only the slots that carry a peak surcharge
        return out;
    }
}

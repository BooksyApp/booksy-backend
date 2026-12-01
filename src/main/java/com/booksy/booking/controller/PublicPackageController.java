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

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final PackagePlanner planner;
    private final ClientService clientService;
    private final JdbcTemplate jdbc;
    private final com.booksy.booking.service.SlotHoldService holds;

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

    public record PackageHoldRequest(
            @jakarta.validation.constraints.NotBlank String date,
            @jakarta.validation.constraints.NotBlank String startTime,
            @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(6) Integer partySize,
            @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 64) String holderKey) {}

    /** Hold every segment of the package for five minutes while the customer checks out. */
    @PostMapping("/api/public/studios/{studioId}/packages/{serviceId}/holds")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> hold(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId,
            @RequestBody @jakarta.validation.Valid PackageHoldRequest body,
            Authentication auth) {
        if (body.partySize() != null && body.partySize() > 1) requireFeature("group_booking", studioId);
        boolean vip = auth != null && auth.isAuthenticated() && clientService.isVipClient(studioId, auth.getName());
        var r = holds.holdPackage(studioId, serviceId, body.partySize() == null ? 1 : body.partySize(),
                com.booksy.util.TimeParsing.parseDate(body.date(), "date"),
                com.booksy.util.TimeParsing.parseTime(body.startTime(), "startTime"), body.holderKey(), vip);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("holdId", r.holdId().toString());
        out.put("expiresAt", r.expiresAt());
        return out;
    }
}

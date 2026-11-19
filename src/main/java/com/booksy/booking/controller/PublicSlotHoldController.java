package com.booksy.booking.controller;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.ClientService;
import com.booksy.booking.service.SlotHoldService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.util.TimeParsing;

/** UX-2: hold a time for five minutes while the customer confirms. Public — no account yet. */
@RestController
@RequestMapping("/api/public/studios/{studioId}/holds")
@RequiredArgsConstructor
public class PublicSlotHoldController {

    private final SlotHoldService holds;
    private final ClientService clientService;

    public record HoldRequest(
            @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Long serviceId,
            @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) List<Long> serviceIds,
            Integer extraMinutes,
            @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Integer staffId,
            @NotBlank String date,
            @NotBlank String startTime,
            @NotBlank @Size(max = 64) String holderKey) {}

    public record HoldResponse(String holdId, Instant expiresAt) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public HoldResponse create(@PathVariable @IdOf(PublicIdKind.BUSINESS) int studioId, @RequestBody @jakarta.validation.Valid HoldRequest body,
                                                    Authentication auth) {
        List<Long> ids = body.serviceIds() != null && !body.serviceIds().isEmpty()
                ? body.serviceIds()
                : (body.serviceId() != null ? List.of(body.serviceId()) : List.of());
        SlotHoldService.HoldResult r = holds.hold(studioId, ids, body.extraMinutes(), body.staffId(),
                TimeParsing.parseDate(body.date(), "date"), TimeParsing.parseTime(body.startTime(), "startTime"),
                body.holderKey(),
                // FG-W4-03: a VIP client may hold a time inside the minimum notice.
                auth != null && auth.isAuthenticated() && clientService.isVipClient(studioId, auth.getName()));
        return new HoldResponse(r.holdId().toString(), r.expiresAt());
    }

    @DeleteMapping("/{holdId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void release(@PathVariable @IdOf(PublicIdKind.BUSINESS) int studioId, @PathVariable String holdId,
                        @RequestParam String holderKey) {
        try {
            holds.release(UUID.fromString(holdId), holderKey);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid holdId");
        }
    }
}

package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.StaffTargetService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W5-01: GET /api/businesses/{id}/staff-targets?month=yyyy-MM (targets next to the month's
 * actuals) and PUT /api/businesses/{id}/staff-targets/{staffId}?month=yyyy-MM. The month comes
 * from the browser, so the server's own time zone never decides which month is "this one".
 * Owner and managers only (TeamPermissions).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/businesses/{businessId}/staff-targets")
@IdsOut(value = PublicIdKind.BUSINESS, keys = {@IdsOut.Key(name = "staffId", kind = PublicIdKind.STAFF)})
public class StaffTargetController {

    private final StaffTargetService targets;

    public record StaffTargetRequest(BigDecimal revenueTarget, Integer bookingsTarget) {}

    @GetMapping
    public List<Map<String, Object>> progress(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestParam String month) {
        return targets.progress(businessId, monthOf(month));
    }

    @PutMapping("/{staffId}")
    public void set(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
            @RequestParam String month,
            @RequestBody StaffTargetRequest body) {
        targets.set(businessId, staffId, monthOf(month), body.revenueTarget(),
                body.bookingsTarget() == null ? 0 : body.bookingsTarget());
    }

    private static YearMonth monthOf(String month) {
        try {
            return YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The month must be yyyy-MM");
        }
    }
}

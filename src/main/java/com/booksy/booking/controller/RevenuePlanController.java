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

import com.booksy.booking.service.RevenuePlanService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W5-06: GET /api/businesses/{id}/revenue-plan?year=yyyy (12 months: plan and actual) and
 * PUT /api/businesses/{id}/revenue-plan/{yyyy-MM}. Analytics permission (TeamPermissions).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/businesses/{businessId}/revenue-plan")
public class RevenuePlanController {

    private final RevenuePlanService plans;

    public record RevenuePlanRequest(BigDecimal amount) {}

    @GetMapping
    public List<Map<String, Object>> year(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestParam int year) {
        if (year < 2000 || year > 2100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The year is out of range");
        }
        return plans.year(businessId, year);
    }

    @PutMapping("/{month}")
    public void set(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @PathVariable String month,
            @RequestBody RevenuePlanRequest body) {
        plans.set(businessId, monthOf(month), body.amount());
    }

    private static YearMonth monthOf(String month) {
        try {
            return YearMonth.parse(month);
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The month must be yyyy-MM");
        }
    }
}

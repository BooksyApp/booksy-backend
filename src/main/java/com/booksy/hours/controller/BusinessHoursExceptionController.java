package com.booksy.hours.controller;

import java.util.List;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.hours.dto.BusinessHoursExceptionDto;
import com.booksy.hours.service.BusinessHoursExceptionService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #257: manage per-date business-hours exceptions (holiday closures, single
 * custom-hours days) — the salon owner's counterpart to the weekly-recurring
 * schedule in {@link BusinessHoursController}.
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.BUSINESS_HOURS_EXCEPTION)
@RestController
@RequestMapping("/api/business-hours-exceptions")
@RequiredArgsConstructor
@Slf4j
public class BusinessHoursExceptionController {

    private final BusinessHoursExceptionService service;

    /** GET /api/business-hours-exceptions/business/{businessId} */
    @GetMapping("/business/{businessId}")
    public List<BusinessHoursExceptionDto> listByBusiness(@PathVariable Long businessId) {
        return service.listByBusiness(businessId);
    }

    /** POST /api/business-hours-exceptions */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BusinessHoursExceptionDto create(@Valid @RequestBody BusinessHoursExceptionDto req) {
        log.info("POST business-hours-exception businessId={} {}..{}", req.businessId(), req.startDate(), req.endDate());
        return service.create(req);
    }

    /** DELETE /api/business-hours-exceptions/{id}?businessId={businessId} */
    @DeleteMapping("/{id}")
    public void delete(@PathVariable @IdOf(PublicIdKind.BUSINESS_HOURS_EXCEPTION) Long id, @RequestParam Long businessId) {
        service.delete(id, businessId);
    }
}

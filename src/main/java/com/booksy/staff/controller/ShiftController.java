package com.booksy.staff.controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.staff.dto.ShiftCreateRequest;
import com.booksy.staff.dto.ShiftUpdateRequest;
import com.booksy.staff.service.ShiftService;

/**
 * Thin HTTP layer for {@code /api/shifts/**} (routed here from the gateway).
 * SQL and validation live in {@link ShiftService} (#72).
 *
 * Shifts are staff-level schedule overrides (different from recurring working hours).
 */
@RestController
@RequestMapping("/api/shifts")
@RequiredArgsConstructor
@IdsOut(PublicIdKind.SHIFT)
public class ShiftController {

    private final ShiftService shifts;

    /** GET /api/shifts/business/{businessId}/date/{date} */
    @GetMapping("/business/{businessId}/date/{date}")
    public List<Map<String, Object>> getShiftsByBusinessAndDate(
            @PathVariable Long businessId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return shifts.listByBusinessAndDate(businessId, date);
    }

    /** GET /api/shifts/staff/{staffId}/date/{date} */
    @GetMapping("/staff/{staffId}/date/{date}")
    public List<Map<String, Object>> getShiftsByStaffAndDate(
            @PathVariable @IdOf(PublicIdKind.STAFF) Long staffId,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return shifts.listByStaffAndDate(staffId, date);
    }

    /** POST /api/shifts/business/{businessId} */
    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createShift(
            @PathVariable Long businessId,
            @jakarta.validation.Valid @RequestBody ShiftCreateRequest body) {
        return shifts.create(businessId, body);
    }

    /** PUT /api/shifts/{id}/business/{businessId} */
    @PutMapping("/{id}/business/{businessId}")
    public Map<String, Object> updateShift(
            @PathVariable @IdOf(PublicIdKind.SHIFT) Long id,
            @PathVariable Long businessId,
            @jakarta.validation.Valid @RequestBody ShiftUpdateRequest body) {
        return shifts.update(id, businessId, body);
    }

    /** DELETE /api/shifts/{id}/business/{businessId} */
    @DeleteMapping("/{id}/business/{businessId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteShift(@PathVariable @IdOf(PublicIdKind.SHIFT) Long id, @PathVariable Long businessId) {
        shifts.delete(id, businessId);
    }
}

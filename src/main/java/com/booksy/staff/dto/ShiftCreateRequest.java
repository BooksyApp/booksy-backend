package com.booksy.staff.dto;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #72: typed body for {@code POST /api/shifts/business/{businessId}}, replacing the
 * raw {@code Map<String,Object>}. {@code shiftDate} is the canonical key; {@code date}
 * is kept as a legacy alias (the old handler accepted either). All times/dates stay
 * as strings parsed through {@code com.booksy.util.TimeParsing} in the service, so
 * accepted formats are unchanged.
 */
public record ShiftCreateRequest(
        @IdOf(PublicIdKind.STAFF) Long staffId,
        String shiftDate,
        String date,
        String startTime,
        String endTime,
        String notes
) {
}

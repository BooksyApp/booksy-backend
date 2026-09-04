package com.booksy.staff.dto;

/**
 * #72: typed body for {@code PUT /api/shifts/{id}/business/{businessId}}. Every field
 * is optional — a null leaves that column unchanged (the SQL uses {@code COALESCE}).
 */
public record ShiftUpdateRequest(
        String shiftDate,
        String startTime,
        String endTime,
        String notes
) {
}

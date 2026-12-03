package com.booksy.staff.dto;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record StaffDto(
        Long id,
        Long businessId,
        String role,
        String name,
        String email,
        String phone,
        String position,
        String avatarUrl,
        Map<DayOfWeek, LocalTime> workingHoursStart,
        Map<DayOfWeek, LocalTime> workingHoursEnd,
        /** NONE / SENT / ACCEPTED / EXPIRED / FAILED — only on the salon's own team endpoints. */
        String inviteStatus,
        String inviteSentAt,
        String inviteExpiresAt,
        /** IOS / ANDROID, null when not chosen (legacy). */
        String platform,
        /** false = hidden specialist (not in calendar columns / public page / online booking). */
        Boolean visible
) {
    public StaffDto withInvite(String status, String sentAt, String expiresAt) {
        return new StaffDto(id, businessId, role, name, email, phone, position, avatarUrl,
                workingHoursStart, workingHoursEnd, status, sentAt, expiresAt, platform, visible);
    }
}

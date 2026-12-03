package com.booksy.staff.dto;

import java.util.Map;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Request DTO for creating or updating a staff member.
 *
 * <p>The {@code schedule} map uses DayOfWeek names as keys (e.g. "MONDAY") and a two-element
 * String array where index 0 is the start time and index 1 is the end time (both "HH:mm").</p>
 *
 * <p>Example:</p>
 * <pre>
 * {
 *   "businessId": 1,
 *   "name": "Alice",
 *   "schedule": {
 *     "MONDAY": ["09:00", "17:00"],
 *     "WEDNESDAY": ["10:00", "18:00"]
 *   }
 * }
 * </pre>
 */
public record StaffCreateRequest(
        @Positive(message = "businessId must be positive") @IdOf(PublicIdKind.BUSINESS) Long businessId,
        @Size(max = 255, message = "name must be at most 255 characters") String name,
        @Email(message = "email must be valid") String email,
        @Size(max = 50) String phone,
        @Size(max = 255) String position,
        @Size(max = 500) String avatarUrl,
        Map<String, String[]> schedule,
        /**
         * #55: salon-hub has always sent this ("Invite and create Booksy account?", on by
         * default) and the record had no field for it, so Jackson dropped it silently and
         * the "ADD AND SEND INVITE" button never produced an invitation.
         */
        Boolean inviteAndCreateAccount,
        /**
         * salon-hub's "Show in calendar" switch on the edit page has always been sent and
         * the record had no field for it, so Jackson dropped it and the switch did
         * nothing — the same silent-drop as inviteAndCreateAccount above (#55).
         */
        Boolean isActive,
        /** Deprecated and ignored: every invited member is queued for Android testing. Accepted so older hub builds do not break. */
        @Size(max = 20) String platform,
        /** Optional: false hides the member from calendar columns, public page and online booking. */
        Boolean visible
) {
    /** Pre-visibility shape (callers that never set it). */
    public StaffCreateRequest(Long businessId, String name, String email, String phone, String position,
            String avatarUrl, Map<String, String[]> schedule, Boolean inviteAndCreateAccount, Boolean isActive,
            String platform) {
        this(businessId, name, email, phone, position, avatarUrl, schedule, inviteAndCreateAccount, isActive,
                platform, null);
    }
}

package com.booksy.business.dto;

/** A staff member in a studio's public profile. */
public record PublicStaffDto(
        long id,
        String fullName,
        String role,
        /** Their photo (staff.avatar_url), or null for initials. */
        String avatarUrl,
        /**
         * The services this person can be booked for — so "book with Anna" can list only
         * Anna's. Same rule as availability: a service assigned to nobody is everyone's.
         */
        java.util.List<Long> serviceIds
) {}

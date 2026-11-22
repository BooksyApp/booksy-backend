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
        java.util.List<Long> serviceIds,
        /**
         * UX-19: the earliest free start in the next 14 days (salon-local ISO datetime), or
         * null. Only filled by the single-salon endpoint — computing it per salon for the
         * directory would be a scan.
         */
        java.time.LocalDateTime nextFree,
        /**
         * FG-W2-02: only the services where this person has their own price and/or duration
         * (null = the service's own). Empty when they charge the service price everywhere.
         */
        java.util.List<ServiceTerm> serviceTerms,
        /** Average of this specialist's review ratings (1 decimal), null when none. */
        Double rating,
        int reviewCount
) {
    public record ServiceTerm(Long serviceId, Double price, Integer durationMinutes) {}
}

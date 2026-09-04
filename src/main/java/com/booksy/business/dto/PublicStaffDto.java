package com.booksy.business.dto;

/** A staff member in a studio's public profile. */
public record PublicStaffDto(
        long id,
        String fullName,
        String role
) {}

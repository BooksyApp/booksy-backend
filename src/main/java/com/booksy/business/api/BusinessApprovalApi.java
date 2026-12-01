package com.booksy.business.api;

import java.time.LocalDateTime;

/**
 * Founder rule 2026-12-02: a new salon is reviewed by booqi before its owner can use the product.
 * Published so the {@code auth} module can tell the apps where the owner stands.
 */
public interface BusinessApprovalApi {

    /** PENDING / APPROVED / REJECTED; status null = the user has no salon. */
    record SalonApproval(String status, String rejectedReason, String businessName,
                         LocalDateTime submittedAt, LocalDateTime decidedAt) {}

    SalonApproval forUser(long userId);
}

package com.booksy.business.api;

/**
 * #230: published so the {@code auth} module can create a business at registration
 * time without reaching into {@code business.service} directly
 * ({@code ModuleBoundariesTest} allows {@code ..business.api..} only).
 */
public interface BusinessProvisioningApi {

    /**
     * Creates a business owned by {@code ownerId} and points {@code users.business_id}
     * at it (only if that user has no business yet). Returns the new business id, or
     * the existing primary business id if the owner already has one.
     */
    long provisionForOwner(long ownerId, String businessName);

    /**
     * Stores how the salon found booqi. {@code source} is one of referral, instagram, sales,
     * search, other (anything else, or null with a detail, is stored as other); a null source
     * with no detail stores nothing. {@code detail} is free text, trimmed to 255 characters.
     */
    void recordAcquisition(long businessId, String source, String detail);
}

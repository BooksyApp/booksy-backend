package com.booksy.catalog.api;

/**
 * Scheduling-relevant view of a catalog service. All time values are minutes.
 * {@code bookingInterval} 0 means "step by duration".
 */
public record ServiceInfo(
        long id,
        Long businessId,
        String name,
        int durationMinutes,
        int bookingInterval,
        int paddingBefore,
        int paddingAfter,
        int processingDuring,
        int processingAfter
) {
}

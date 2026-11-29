package com.booksy.catalog.api;

/**
 * Scheduling-relevant view of a catalog service. All time values are minutes.
 * {@code bookingInterval}: minutes between offered start times for this service; 0 = the salon's own step.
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
        int processingAfter,
        /** Clients one staff member can take at once; 1 = one at a time, 0 = no limit. */
        int parallelClients
) {
    public ServiceInfo(long id, Long businessId, String name, int durationMinutes, int bookingInterval,
                       int paddingBefore, int paddingAfter, int processingDuring, int processingAfter) {
        this(id, businessId, name, durationMinutes, bookingInterval, paddingBefore, paddingAfter,
                processingDuring, processingAfter, 1);
    }
}

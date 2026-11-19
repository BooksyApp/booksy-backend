package com.booksy.catalog.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * FG-W5-10: services of one salon pushed to the owner's other salons. The source salon is the
 * ?businessId= query parameter; targets are resolved only among the caller's own salons.
 */
public record CentralPushRequest(List<UUID> serviceIds, List<UUID> targetBusinessIds, boolean lockPrice,
                                 List<PriceOverride> overrides) {

    /** A price chosen for one service in one target salon, instead of the source salon's price. */
    public record PriceOverride(UUID serviceId, UUID targetBusinessId, BigDecimal price) {}

    public CentralPushRequest(List<UUID> serviceIds, List<UUID> targetBusinessIds, boolean lockPrice) {
        this(serviceIds, targetBusinessIds, lockPrice, null);
    }
}

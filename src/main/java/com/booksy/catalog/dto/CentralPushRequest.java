package com.booksy.catalog.dto;

import java.util.List;
import java.util.UUID;

/**
 * FG-W5-10: services of one salon pushed to the owner's other salons. The source salon is the
 * ?businessId= query parameter; targets are resolved only among the caller's own salons.
 */
public record CentralPushRequest(List<UUID> serviceIds, List<UUID> targetBusinessIds, boolean lockPrice) {}

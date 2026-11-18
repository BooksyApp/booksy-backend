package com.booksy.catalog.api;

import java.math.BigDecimal;

/** FG-W2-02: a staff member's own price / duration for a service; null = the service's own. */
public record StaffServiceOverride(long staffId, BigDecimal price, Integer durationMinutes) {}

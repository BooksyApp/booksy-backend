package com.booksy.catalog.dto;

import java.util.List;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Request body for setting the services a single staff member can perform.
 * {@code serviceIds} is the complete desired set; the server reconciles the
 * staff's assignments to match (adding/removing links), scoped to one business.
 */
public record StaffServicesRequest(@IdOf(PublicIdKind.SERVICE) List<Long> serviceIds) {
}

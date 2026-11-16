package com.booksy.payment.dto;

import java.math.BigDecimal;

import jakarta.validation.constraints.Size;

/**
 * #72: typed body for {@code POST /api/commission-rules}. Defaults
 * ({@code type=PERCENTAGE}, {@code category=DEFAULT}, {@code value=0},
 * {@code isActive=true}) and the PERCENTAGE 0–100 / non-negative check (#180) are
 * applied in {@link com.booksy.payment.CommissionService}.
 *
 * <p>{@code PUT /api/commission-rules/{id}} stays on a raw {@code Map} — it needs to
 * tell "key sent with null" from "key absent" to clear {@code staff_id}/{@code service_id}
 * (#176), which a record cannot express.
 */
public record CommissionRuleRequest(
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId,
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId,
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SERVICE) Long serviceId,
        @Size(max = 50) String category,
        @Size(max = 20) String type,
        BigDecimal value,
        @Size(max = 255) String description,
        Boolean isActive
) {}

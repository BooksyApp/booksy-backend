package com.booksy.growth.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.*;

import com.booksy.growth.dto.RedeemPointsRequest;
import com.booksy.growth.service.LoyaltyService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #300: loyalty points, tenant-scoped by the {@code /business/{id}} path segment
 * (TenantAuthorizationFilter enforces ownership).
 *
 *   GET  /api/loyalty/business/{bid}/client/{cid}          {balance, ledger}
 *   POST /api/loyalty/business/{bid}/client/{cid}/redeem   {points} -> {discount, balance}
 */
@RestController
@RequestMapping("/api/loyalty")
public class LoyaltyController {

    private final LoyaltyService loyalty;

    public LoyaltyController(LoyaltyService loyalty) {
        this.loyalty = loyalty;
    }

    @GetMapping("/business/{businessId}/client/{clientId}")
    public Map<String, Object> account(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return Map.of(
                "businessId", businessId,
                "clientId", clientId,
                "balance", loyalty.balance(businessId, clientId),
                "ledger", loyalty.ledger(businessId, clientId));
    }

    @PostMapping("/business/{businessId}/client/{clientId}/redeem")
    public Map<String, Object> redeem(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
                                      @Valid @RequestBody RedeemPointsRequest body) {
        BigDecimal discount = loyalty.redeem(businessId, clientId, body.points());
        return Map.of("discount", discount, "balance", loyalty.balance(businessId, clientId));
    }

    /** #300: convenience — the ledger only. */
    @GetMapping("/business/{businessId}/client/{clientId}/ledger")
    public List<Map<String, Object>> ledger(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return loyalty.ledger(businessId, clientId);
    }
}

package com.booksy.growth.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.growth.dto.PromoCodeRequest;
import com.booksy.growth.service.PromoService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #303: promo codes, tenant-scoped by the {@code /business/{id}} path segment.
 *
 *   POST   /api/promo-codes/business/{bid}                 create
 *   GET    /api/promo-codes/business/{bid}                 list
 *   DELETE /api/promo-codes/business/{bid}/{id}            deactivate
 *   GET    /api/promo-codes/business/{bid}/validate?code=&subtotal=   preview a discount
 */
@RestController
@RequestMapping("/api/promo-codes")
public class PromoController {

    private final PromoService promos;

    public PromoController(PromoService promos) {
        this.promos = promos;
    }

    @GrowthIdsOut.Out(PublicIdKind.PROMO_CODE)
    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@PathVariable long businessId, @Valid @RequestBody PromoCodeRequest body) {
        return promos.create(businessId, body);
    }

    @GrowthIdsOut.Out(PublicIdKind.PROMO_CODE)
    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return promos.list(businessId);
    }

    @GrowthIdsOut.Out(PublicIdKind.PROMO_CODE)
    @DeleteMapping("/business/{businessId}/{id}")
    public Map<String, Object> deactivate(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PROMO_CODE) long id) {
        return promos.deactivate(businessId, id);
    }

    @GetMapping("/business/{businessId}/validate")
    public Map<String, Object> validate(@PathVariable long businessId,
                                        @RequestParam String code,
                                        @RequestParam(defaultValue = "0") BigDecimal subtotal) {
        return Map.of("code", code.trim().toUpperCase(),
                "discount", promos.validate(businessId, code, subtotal));
    }
}

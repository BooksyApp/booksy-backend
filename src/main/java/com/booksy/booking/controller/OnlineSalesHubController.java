package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.GiftCardSaleService;
import com.booksy.booking.service.OnlineSalesSettingsService;
import com.booksy.booking.service.ShopOrderService;
import com.booksy.booking.service.WalletService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W6-05/06/09, the salon's side (salon-hub): online-sales switches, the gift-card list, online
 * shop products and orders, and refunding the unused part of a client's wallet top-up. Hub-only (the
 * AppAudience default); the business is tenant-checked from the path, the client from its own id.
 */
@RestController
@RequiredArgsConstructor
public class OnlineSalesHubController {

    private final OnlineSalesSettingsService settings;
    private final GiftCardSaleService giftCards;
    private final ShopOrderService shop;
    private final WalletService wallet;

    public record SettingsBody(Boolean giftCardsEnabled, BigDecimal giftCardMin, BigDecimal giftCardMax,
                               List<BigDecimal> giftCardPresets, Boolean walletEnabled, BigDecimal walletMin,
                               BigDecimal walletMax) {}

    public record SellOnlineBody(boolean sellOnline) {}

    public record RefundBody(BigDecimal amount) {}

    @GetMapping("/api/businesses/{businessId}/online-sales")
    public Map<String, Object> get(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return giftCards.summary(businessId);
    }

    @PutMapping("/api/businesses/{businessId}/online-sales")
    public Map<String, Object> put(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody SettingsBody b) {
        settings.update(businessId, new OnlineSalesSettingsService.Update(b.giftCardsEnabled(), b.giftCardMin(),
                b.giftCardMax(), b.giftCardPresets(), b.walletEnabled(), b.walletMin(), b.walletMax()));
        return giftCards.summary(businessId);
    }

    @GetMapping("/api/businesses/{businessId}/online-sales/gift-cards")
    public List<Map<String, Object>> giftCardList(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return giftCards.listForBusiness(businessId);
    }

    @GetMapping("/api/businesses/{businessId}/shop/products")
    public List<Map<String, Object>> products(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return shop.hubProducts(businessId);
    }

    @PutMapping("/api/businesses/{businessId}/shop/products/{productId}")
    public Map<String, Object> sellOnline(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @PathVariable @IdOf(PublicIdKind.PRODUCT) long productId, @RequestBody SellOnlineBody b) {
        shop.setSellOnline(businessId, productId, b.sellOnline());
        return Map.of("sellOnline", b.sellOnline());
    }

    @GetMapping("/api/businesses/{businessId}/shop/orders")
    public List<Map<String, Object>> orders(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestParam(required = false) String status) {
        return shop.hubOrders(businessId, status == null || status.isBlank() ? null : status.toUpperCase());
    }

    @PostMapping("/api/businesses/{businessId}/shop/orders/{orderId}/ready")
    public Map<String, Object> ready(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @PathVariable String orderId) {
        return shop.markReady(businessId, uuid(orderId));
    }

    @PostMapping("/api/businesses/{businessId}/shop/orders/{orderId}/picked-up")
    public Map<String, Object> pickedUp(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @PathVariable String orderId) {
        return shop.markPickedUp(businessId, uuid(orderId));
    }

    @PostMapping("/api/businesses/{businessId}/shop/orders/{orderId}/cancel")
    public Map<String, Object> cancel(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
            @PathVariable String orderId) {
        return shop.cancel(businessId, uuid(orderId));
    }

    /** A client's wallet top-ups at this salon, with how much of each can still go back. */
    @GetMapping("/api/clients/{clientId}/wallet/top-ups")
    public List<Map<String, Object>> topUps(@PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
            @RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return wallet.topUps(businessId, clientId);
    }

    @PostMapping("/api/clients/{clientId}/wallet/top-ups/{topUpId}/refund")
    public Map<String, Object> refundTopUp(@PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
            @PathVariable String topUpId, @RequestParam @IdOf(PublicIdKind.BUSINESS) long businessId,
            @RequestBody(required = false) RefundBody b) {
        return wallet.refundTopUp(businessId, clientId, uuid(topUpId), b == null ? null : b.amount());
    }

    private static UUID uuid(String id) {
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        }
    }
}

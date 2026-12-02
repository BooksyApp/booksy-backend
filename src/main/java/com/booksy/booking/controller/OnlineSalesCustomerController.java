package com.booksy.booking.controller;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.GiftCardSaleService;
import com.booksy.booking.service.OnlineSalesSettingsService;
import com.booksy.booking.service.PaymentService;
import com.booksy.booking.service.ShopOrderService;
import com.booksy.booking.service.WalletService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W6-05/06/09, the customer's side (booqi-web). The buyer is always the verified principal's
 * email; amounts are never read from the request. {@code /api/customer/**} is web-only in AppAudience.
 * The one public route is the read-only {@code /api/public/salons/{id}/online-sales}, which is empty
 * while the platform has no Stripe keys.
 */
@RestController
@RequiredArgsConstructor
public class OnlineSalesCustomerController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final OnlineSalesSettingsService settings;
    private final GiftCardSaleService giftCards;
    private final WalletService wallet;
    private final ShopOrderService shop;
    private final PaymentService payments;

    public record GiftCardBody(BigDecimal amount, String recipientName, String recipientEmail, String message,
                               String locale, String successUrl, String cancelUrl) {}

    public record TopUpBody(BigDecimal amount, String successUrl, String cancelUrl) {}

    public record ShopLine(String productId, int quantity) {}

    public record ShopBody(List<ShopLine> items, Boolean useWallet, String locale, String successUrl, String cancelUrl) {}

    /** Public: what this salon sells online. Everything is off and empty without Stripe keys. */
    @GetMapping("/api/public/salons/{salonId}/online-sales")
    public Map<String, Object> publicView(@PathVariable @IdOf(PublicIdKind.BUSINESS) Long salonId) {
        boolean stripe = payments.isOnlinePaymentsLive();
        OnlineSalesSettingsService.Settings s = settings.get(salonId);
        Map<String, Object> gift = new LinkedHashMap<>();
        boolean giftOn = stripe && s.giftCardsEnabled()
                && !com.booksy.platform.features.FeatureGate.off(features, "gift_cards", salonId);
        gift.put("enabled", giftOn);
        if (giftOn) {
            gift.put("min", s.giftCardMin());
            gift.put("max", s.giftCardMax());
            gift.put("presets", s.giftCardPresets());
        }
        List<Map<String, Object>> products = stripe ? shop.catalog(salonId) : List.of();
        Map<String, Object> shopView = new LinkedHashMap<>();
        shopView.put("enabled", !products.isEmpty());
        shopView.put("products", products);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", stripe);
        out.put("currency", settings.currencyOf(salonId));
        out.put("giftCards", gift);
        out.put("wallet", Map.of("enabled", stripe && s.walletEnabled()));
        out.put("shop", shopView);
        return out;
    }

    @PostMapping("/api/customer/salons/{salonId}/gift-cards/checkout")
    public Map<String, String> giftCardCheckout(Authentication auth,
            @PathVariable @IdOf(PublicIdKind.BUSINESS) Long salonId, @RequestBody GiftCardBody body) {
        requireFeature("gift_cards", salonId);
        return giftCards.startCheckout(email(auth), salonId, new GiftCardSaleService.Request(body.amount(),
                body.recipientName(), body.recipientEmail(), body.message(), body.locale(), body.successUrl(),
                body.cancelUrl()));
    }

    @GetMapping("/api/customer/salons/{salonId}/wallet")
    public Map<String, Object> walletView(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) Long salonId) {
        return wallet.customerView(email(auth), salonId);
    }

    @PostMapping("/api/customer/salons/{salonId}/wallet/top-up")
    public Map<String, String> topUp(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) Long salonId,
            @RequestBody TopUpBody body) {
        return wallet.startTopUp(email(auth), salonId, body.amount(), body.successUrl(), body.cancelUrl());
    }

    @PostMapping("/api/customer/salons/{salonId}/shop/checkout")
    public Map<String, Object> shopCheckout(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) Long salonId,
            @RequestBody ShopBody body) {
        List<ShopOrderService.Line> lines = body.items() == null ? List.of()
                : body.items().stream().map(l -> new ShopOrderService.Line(l.productId(), l.quantity())).toList();
        return shop.startCheckout(email(auth), salonId, new ShopOrderService.Checkout(lines,
                Boolean.TRUE.equals(body.useWallet()), body.locale(), body.successUrl(), body.cancelUrl()));
    }

    @GetMapping("/api/customer/shop/orders")
    public List<Map<String, Object>> myOrders(Authentication auth) {
        return shop.myOrders(email(auth));
    }

    private static String email(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }
}

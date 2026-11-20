package com.booksy.booking.service;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * FG-W6-05/06/09: routes a verified Stripe checkout event to the online product it paid for (a gift
 * card, a wallet top-up or a shop order). Each handler is idempotent on its own order row, on top of
 * the event-id dedupe in {@link PaymentWebhookService}, so a redelivery can never issue a second card,
 * credit the wallet twice or pay an order twice.
 */
@Component
@Slf4j
public class OnlinePurchaseWebhook {

    private final GiftCardSaleService giftCards;
    private final WalletService wallet;
    private final ShopOrderService shop;
    private com.booksy.payment.api.WalletApi booqiWallet;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setBooqiWallet(com.booksy.payment.api.WalletApi booqiWallet) {
        this.booqiWallet = booqiWallet;
    }

    public OnlinePurchaseWebhook(GiftCardSaleService giftCards, WalletService wallet, ShopOrderService shop) {
        this.giftCards = giftCards;
        this.wallet = wallet;
        this.shop = shop;
    }

    static boolean isOnlinePurchase(String paymentType) {
        return "giftcard".equals(paymentType) || "wallet_topup".equals(paymentType) || "shop_order".equals(paymentType)
                || "booqi_wallet_topup".equals(paymentType);
    }

    /** @return true when the event belonged to one of the online products and was handled here */
    public boolean handle(String eventType, JsonNode object) {
        String type = object.path("metadata").path("paymentType").asText("");
        if (!isOnlinePurchase(type)) return false;
        boolean paid = "checkout.session.completed".equals(eventType)
                || "checkout.session.async_payment_succeeded".equals(eventType);
        if (paid) {
            String payment = object.path("payment_status").asText("paid");
            if (!"paid".equals(payment)) {
                log.info("Online purchase ({}) completed but not paid yet ({}) - waiting", type, payment);
                return true;
            }
            switch (type) {
                case "booqi_wallet_topup" -> {
                    if (booqiWallet != null) {
                        booqiWallet.onTopupPaid(object.path("id").asText(null),
                                object.path("metadata").path("topupRef").asText(null),
                                java.math.BigDecimal.valueOf(object.path("amount_total").asLong(0), 2));
                    }
                }
                case "giftcard" -> giftCards.onPaid(object);
                case "wallet_topup" -> wallet.onPaid(object);
                default -> shop.onPaid(object);
            }
        } else if ("shop_order".equals(type)
                && ("checkout.session.expired".equals(eventType) || "checkout.session.async_payment_failed".equals(eventType))) {
            shop.onExpired(object);
        }
        return true;
    }
}

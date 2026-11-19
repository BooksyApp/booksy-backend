package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.api.ProductApi;
import com.booksy.growth.api.StoredValueApi;
import com.booksy.notification.api.PlatformMessageApi;
import com.booksy.platform.web.RedirectUrlValidator;

/**
 * FG-W6-05/06/09: the three online products on Stripe. A redelivered webhook never issues a second
 * card, credits the wallet twice or pays an order twice, and the wallet never goes below zero except
 * through the till's existing debt path.
 */
class OnlinePurchasesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PaymentService payments = mock(PaymentService.class);
    private final ClientBalanceService balances = mock(ClientBalanceService.class);
    private final StoredValueApi storedValue = mock(StoredValueApi.class);
    private final PlatformMessageApi messages = mock(PlatformMessageApi.class);
    private final RedirectUrlValidator redirects = mock(RedirectUrlValidator.class);
    private final OnlineSalesSettingsService settings = new OnlineSalesSettingsService(jdbc, payments);

    private static JsonNode json(String s) {
        try {
            return MAPPER.readTree(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- gift cards

    @Test
    @DisplayName("gift card webhook: the card and the email happen once, a redelivery does nothing")
    void giftCardWebhookIsIdempotent() {
        GiftCardSaleService svc = new GiftCardSaleService(jdbc, payments, settings, redirects, storedValue, messages);
        UUID order = UUID.randomUUID();
        JsonNode event = json("{\"payment_intent\":\"pi_1\",\"amount_total\":5000,\"metadata\":"
                + "{\"paymentType\":\"giftcard\",\"giftCardOrderId\":\"" + order + "\"}}");
        Map<String, Object> pending = Map.of("id", 7L, "amount", new BigDecimal("50.00"));
        Map<String, Object> details = new HashMap<>();
        details.put("id", 7L);
        details.put("business_id", 3L);
        details.put("amount", new BigDecimal("50.00"));
        details.put("currency", "AZN");
        details.put("buyer_name", "Aysel");
        details.put("recipient_name", "Nigar");
        details.put("recipient_email", "nigar@x.az");
        details.put("message", "Happy birthday");
        details.put("locale", "az");
        when(jdbc.queryForList(contains("FROM gift_card_orders WHERE public_id"), any(Object[].class)))
                .thenReturn(List.of(pending))     // first delivery: still PENDING
                .thenReturn(List.of());           // redelivery: already PAID
        when(jdbc.queryForMap(contains("FROM gift_card_orders WHERE public_id"), any(Object[].class))).thenReturn(details);
        when(jdbc.queryForObject(contains("SELECT name FROM businesses"), eq(String.class), any(Object[].class)))
                .thenReturn("Salon Nur");
        when(storedValue.issueOnlineGiftCard(3L, new BigDecimal("50.00"), "nigar@x.az", 7L)).thenReturn(11L);
        when(storedValue.giftCardCode(11L)).thenReturn("ABCD1234ABCD1234");

        svc.onPaid(event);
        svc.onPaid(event);

        verify(storedValue, times(1)).issueOnlineGiftCard(anyLong(), any(), any(), anyLong());
        verify(messages, times(1)).sendGiftCardReceived(eq("nigar@x.az"), eq(3L), eq("Salon Nur"), eq("Nigar"),
                eq("Aysel"), eq("Happy birthday"), eq(new BigDecimal("50.00")), eq("AZN"), eq("ABCD1234ABCD1234"), eq("az"));
    }

    @Test
    @DisplayName("gift card webhook: a payment of the wrong amount issues no card")
    void giftCardAmountMismatchIssuesNothing() {
        GiftCardSaleService svc = new GiftCardSaleService(jdbc, payments, settings, redirects, storedValue, messages);
        UUID order = UUID.randomUUID();
        when(jdbc.queryForList(contains("FROM gift_card_orders WHERE public_id"), any(Object[].class)))
                .thenReturn(List.of(Map.of("id", 7L, "amount", new BigDecimal("50.00"))));
        svc.onPaid(json("{\"amount_total\":100,\"metadata\":{\"giftCardOrderId\":\"" + order + "\"}}"));
        verify(storedValue, never()).issueOnlineGiftCard(anyLong(), any(), any(), anyLong());
        verify(jdbc, never()).update(contains("SET status = 'PAID'"), any(Object[].class));
    }

    @Test
    @DisplayName("gift card checkout: no Stripe keys, a salon that has it off, or an amount outside min/max is refused")
    void giftCardCheckoutGuards() {
        GiftCardSaleService svc = new GiftCardSaleService(jdbc, payments, settings, redirects, storedValue, messages);
        GiftCardSaleService.Request ok = new GiftCardSaleService.Request(new BigDecimal("50"), "Nigar", "n@x.az", null,
                "az", null, null);
        when(payments.isOnlineEnabled()).thenReturn(false);
        assertThatThrownBy(() -> svc.startCheckout("a@x.az", 3L, ok)).isInstanceOf(ResponseStatusException.class);

        when(payments.isOnlineEnabled()).thenReturn(true);
        // no settings row: defaults, gift cards off
        when(jdbc.queryForList(contains("FROM online_sales_settings"), any(Object[].class))).thenReturn(List.of());
        assertThatThrownBy(() -> svc.startCheckout("a@x.az", 3L, ok)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");

        Map<String, Object> on = new HashMap<>();
        on.put("gift_cards_enabled", true);
        on.put("gift_card_min", new BigDecimal("10"));
        on.put("gift_card_max", new BigDecimal("100"));
        on.put("gift_card_presets", "25,50");
        on.put("wallet_enabled", false);
        on.put("wallet_min", new BigDecimal("5"));
        on.put("wallet_max", new BigDecimal("500"));
        when(jdbc.queryForList(contains("FROM online_sales_settings"), any(Object[].class))).thenReturn(List.of(on));
        GiftCardSaleService.Request tooMuch = new GiftCardSaleService.Request(new BigDecimal("500"), "Nigar",
                "n@x.az", null, null, null, null);
        assertThatThrownBy(() -> svc.startCheckout("a@x.az", 3L, tooMuch)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        verify(payments, never()).createPurchaseSession(any(), any(), any(), any(), any(), any(), any());
    }

    // ---------------------------------------------------------------- wallet

    @Test
    @DisplayName("wallet webhook: the top-up credits once, a redelivery credits nothing")
    void walletWebhookIsIdempotent() {
        ClientService clients = mock(ClientService.class);
        WalletService svc = new WalletService(jdbc, payments, balances, settings, clients, redirects);
        UUID topUp = UUID.randomUUID();
        JsonNode event = json("{\"payment_intent\":\"pi_2\",\"metadata\":{\"paymentType\":\"wallet_topup\","
                + "\"topUpId\":\"" + topUp + "\"}}");
        Map<String, Object> row = Map.of("id", 4L, "business_id", 3L, "client_id", 8L, "amount", new BigDecimal("20.00"));
        when(jdbc.queryForList(contains("UPDATE wallet_topups"), any(Object[].class)))
                .thenReturn(List.of(row))
                .thenReturn(List.of());

        svc.onPaid(event);
        svc.onPaid(event);

        verify(balances, times(1)).creditTopUp(3L, 8L, 4L, new BigDecimal("20.00"));
    }

    @Test
    @DisplayName("wallet: only the unused part of a top-up can be refunded")
    void refundableIsTheUnusedPart() {
        assertThat(WalletService.refundable(new BigDecimal("50.00"), BigDecimal.ZERO, new BigDecimal("30.00")))
                .isEqualByComparingTo("30.00");   // 20 already spent
        assertThat(WalletService.refundable(new BigDecimal("50.00"), new BigDecimal("10.00"), new BigDecimal("80.00")))
                .isEqualByComparingTo("40.00");   // capped by what the top-up still has
        assertThat(WalletService.refundable(new BigDecimal("50.00"), BigDecimal.ZERO, BigDecimal.ZERO))
                .isEqualByComparingTo("0.00");    // all spent
    }

    @Test
    @DisplayName("wallet: spending more than the credit is refused; only the till's debt path goes negative")
    void walletCannotGoBelowZeroExceptViaDebt() {
        ClientBalanceService real = new ClientBalanceService(jdbc);
        when(jdbc.query(contains("FOR UPDATE"), any(ResultSetExtractor.class), any(Object[].class))).thenReturn(8L);
        // net = -30.00: debt-side minus credit-side, so the client holds 30.00 of credit
        when(jdbc.queryForObject(contains("FROM client_balance_entries"), eq(BigDecimal.class), any(Object[].class)))
                .thenReturn(new BigDecimal("-30.00"));

        assertThatThrownBy(() -> real.spendCredit(3, 8, new BigDecimal("30.01"), 1L, null))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(jdbc, never()).update(contains("'SPEND'"), any(Object[].class));

        real.spendCredit(3, 8, new BigDecimal("30.00"), 1L, null);
        verify(jdbc, times(1)).update(contains("'SPEND'"), any(Object[].class));

        // The existing debt path (a till shortfall) is the one way a balance goes negative.
        real.recordDebt(3, 8, 1L, new BigDecimal("500.00"));
        verify(jdbc).update(contains("'DEBT'"), any(Object[].class));
        assertThat(real.balance(8)).isEqualByComparingTo("30.00");
    }

    // ---------------------------------------------------------------- shop

    @Test
    @DisplayName("shop webhook: an order that is already paid is left alone, no second email")
    void shopWebhookIsIdempotent() {
        ShopOrderService svc = new ShopOrderService(jdbc, payments, balances, mock(ClientService.class), redirects,
                mock(ProductApi.class), messages);
        UUID order = UUID.randomUUID();
        JsonNode event = json("{\"payment_intent\":\"pi_3\",\"amount_total\":2500,\"metadata\":{\"shopOrderId\":\""
                + order + "\"}}");
        Map<String, Object> pending = Map.of("id", 9L, "status", "PENDING_PAYMENT", "card_amount", new BigDecimal("25.00"));
        Map<String, Object> paid = Map.of("id", 9L, "status", "PAID", "card_amount", new BigDecimal("25.00"));
        when(jdbc.queryForList(contains("FROM shop_orders WHERE public_id"), any(Object[].class)))
                .thenReturn(List.of(pending))
                .thenReturn(List.of(paid));
        Map<String, Object> o = new HashMap<>();
        o.put("public_id", order.toString());
        o.put("business_id", 3L);
        o.put("buyer_email", "a@x.az");
        o.put("locale", "ru");
        o.put("total", new BigDecimal("25.00"));
        o.put("currency", "AZN");
        when(jdbc.queryForMap(contains("FROM shop_orders WHERE id"), any(Object[].class))).thenReturn(o);
        when(jdbc.queryForList(contains("FROM shop_order_items"), any(Object[].class)))
                .thenReturn(List.of(Map.of("name", "Shampoo", "quantity", 2, "unit_price", new BigDecimal("12.50"))));
        when(jdbc.queryForObject(contains("SELECT name FROM businesses"), eq(String.class), any(Object[].class)))
                .thenReturn("Salon Nur");

        svc.onPaid(event);
        svc.onPaid(event);

        verify(jdbc, times(1)).update(contains("SET status = 'PAID'"), any(Object[].class));
        verify(messages, times(1)).sendShopOrderPaid(eq("a@x.az"), eq(3L), eq("Salon Nur"), any(), any(),
                eq(new BigDecimal("25.00")), eq("AZN"), eq("ru"));
    }

    @Test
    @DisplayName("shop: an empty cart, a repeated product or a huge quantity is refused before anything is written")
    void shopCartIsValidated() {
        ShopOrderService svc = new ShopOrderService(jdbc, payments, balances, mock(ClientService.class), redirects,
                mock(ProductApi.class), messages);
        when(payments.isOnlineEnabled()).thenReturn(true);
        String id = UUID.randomUUID().toString();
        assertThatThrownBy(() -> svc.startCheckout("a@x.az", 3L,
                new ShopOrderService.Checkout(List.of(), false, null, null, null)))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> svc.startCheckout("a@x.az", 3L, new ShopOrderService.Checkout(
                List.of(new ShopOrderService.Line(id, 1), new ShopOrderService.Line(id, 1)), false, null, null, null)))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> svc.startCheckout("a@x.az", 3L, new ShopOrderService.Checkout(
                List.of(new ShopOrderService.Line(id, 999)), false, null, null, null)))
                .isInstanceOf(ResponseStatusException.class);
        verify(jdbc, never()).queryForMap(contains("INSERT INTO shop_orders"), any(Object[].class));
    }

    // ---------------------------------------------------------------- routing

    @Test
    @DisplayName("the webhook routes each online type to its handler and leaves bookings alone")
    void webhookRouting() {
        GiftCardSaleService gift = mock(GiftCardSaleService.class);
        WalletService wallet = mock(WalletService.class);
        ShopOrderService shop = mock(ShopOrderService.class);
        OnlinePurchaseWebhook hook = new OnlinePurchaseWebhook(gift, wallet, shop);

        JsonNode g = json("{\"payment_status\":\"paid\",\"metadata\":{\"paymentType\":\"giftcard\"}}");
        JsonNode w = json("{\"payment_status\":\"paid\",\"metadata\":{\"paymentType\":\"wallet_topup\"}}");
        JsonNode s = json("{\"payment_status\":\"paid\",\"metadata\":{\"paymentType\":\"shop_order\"}}");
        JsonNode booking = json("{\"metadata\":{\"bookingId\":\"5\"}}");

        assertThat(hook.handle("checkout.session.completed", g)).isTrue();
        assertThat(hook.handle("checkout.session.completed", w)).isTrue();
        assertThat(hook.handle("checkout.session.completed", s)).isTrue();
        assertThat(hook.handle("checkout.session.expired", s)).isTrue();
        assertThat(hook.handle("checkout.session.completed", booking)).isFalse();

        verify(gift).onPaid(g);
        verify(wallet).onPaid(w);
        verify(shop).onPaid(s);
        verify(shop).onExpired(s);
    }

    @Test
    @DisplayName("a duplicate Stripe event id never reaches the online handlers")
    void duplicateEventIsSkipped() {
        OnlinePurchaseWebhook hook = mock(OnlinePurchaseWebhook.class);
        PaymentWebhookService svc = new PaymentWebhookService(jdbc, payments,
                mock(com.booksy.payment.api.CommissionApi.class), mock(PaymentRecoveryService.class),
                mock(com.booksy.payment.api.StripeConnectApi.class), mock(com.booksy.growth.api.PromotionApi.class), hook,
                mock(com.booksy.subscription.api.BillingPurchaseApi.class));
        when(jdbc.update(contains("INSERT INTO stripe_events"), any(Object[].class))).thenReturn(0);

        String result = svc.process("{\"id\":\"evt_1\",\"type\":\"checkout.session.completed\",\"data\":{\"object\":"
                + "{\"metadata\":{\"paymentType\":\"giftcard\"}}}}");

        assertThat(result).isEqualTo("duplicate");
        verify(hook, never()).handle(any(), any());
    }
}

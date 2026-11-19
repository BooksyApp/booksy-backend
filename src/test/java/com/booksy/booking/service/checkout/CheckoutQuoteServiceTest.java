package com.booksy.booking.service.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

/** POS v3: the bill the till shows is priced by the system, in a fixed order. */
class CheckoutQuoteServiceTest {

    private static final int SALON = 1;
    private static final long CLIENT = 7L;
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    /** In-memory salon: one client, a 40.00 service (id 5), nothing else unless a test adds it. */
    static class Fake implements CheckoutQuoteData {
        List<HeldPackage> packages = new ArrayList<>();
        BigDecimal wallet = BigDecimal.ZERO;
        BigDecimal deposit = BigDecimal.ZERO;
        BigDecimal debt = BigDecimal.ZERO;
        long points = 0;

        public boolean clientBelongsTo(int businessId, long clientId) { return businessId == SALON && clientId == CLIENT; }
        public boolean appointmentBelongsTo(int businessId, long appointmentId) { return businessId == SALON; }
        public BigDecimal unitPrice(int businessId, Map<String, Object> item) { return new BigDecimal("40.00"); }
        public List<HeldPackage> packages(int businessId, long clientId) { return packages; }
        public List<HeldMembership> memberships(int businessId, long clientId) { return List.of(); }
        public BookedPromo bookedPromo(int businessId, List<Long> appointmentIds) { return null; }
        public BigDecimal promoDiscount(int businessId, BookedPromo promo, BigDecimal subtotal) { return BigDecimal.ZERO; }
        public BigDecimal depositPaid(int businessId, List<Long> appointmentIds) { return appointmentIds.isEmpty() ? BigDecimal.ZERO : deposit; }
        public BigDecimal prepaidOnline(int businessId, List<Long> appointmentIds) { return BigDecimal.ZERO; }
        public BigDecimal bookedPointsValue(int businessId, List<Long> appointmentIds) { return BigDecimal.ZERO; }
        public BigDecimal walletCredit(long clientId) { return wallet; }
        public BigDecimal debt(long clientId) { return debt; }
        public long pointsBalance(int businessId, long clientId) { return points; }
        public BigDecimal pointsWorth(long p) { return BigDecimal.valueOf(p, 2); }
        public BigDecimal giftCardBalance(int businessId, String code) { return BigDecimal.ZERO; }
        public Instant now() { return NOW; }
    }

    private static Map<String, Object> body(Long clientId, Long appointmentId) {
        Map<String, Object> item = new HashMap<>();
        item.put("lineId", "L1");
        item.put("serviceId", 5);
        item.put("name", "Haircut");
        item.put("quantity", 1);
        Map<String, Object> b = new HashMap<>();
        if (clientId != null) b.put("clientId", clientId);
        if (appointmentId != null) b.put("appointmentIds", List.of(appointmentId));
        b.put("items", List.of(item));
        return b;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> benefits(Map<String, Object> quote) {
        return (List<Map<String, Object>>) ((List<Map<String, Object>>) quote.get("lines")).get(0).get("benefits");
    }

    @Test
    void packageCoveringTheServiceIsConsumedAndTheLineIsFree() {
        Fake f = new Fake();
        f.packages.add(new CheckoutQuoteData.HeldPackage(11L, "5 haircuts", 5L, 3, 5, null, NOW.minusSeconds(86400)));
        Map<String, Object> q = new CheckoutQuoteService(f).quote(SALON, body(CLIENT, null));

        assertThat(benefits(q)).singleElement().satisfies(b -> {
            assertThat(b.get("kind")).isEqualTo("PACKAGE");
            assertThat(b.get("sessionsLeft")).isEqualTo(2);
            assertThat(b.get("sessionsTotal")).isEqualTo(5);
        });
        assertThat((BigDecimal) q.get("due")).isEqualByComparingTo("0");
        assertThat((Map<String, Object>) q.get("coverage")).containsEntry("L1", "PACKAGE");
    }

    @Test
    void anExpiredPackageIsNotApplied() {
        Fake f = new Fake();
        f.packages.add(new CheckoutQuoteData.HeldPackage(11L, "5 haircuts", 5L, 3, 5, NOW.minusSeconds(60), NOW.minusSeconds(864000)));
        Map<String, Object> q = new CheckoutQuoteService(f).quote(SALON, body(CLIENT, null));

        assertThat(benefits(q)).isEmpty();
        assertThat((BigDecimal) q.get("due")).isEqualByComparingTo("40.00");
    }

    @Test
    void walletCreditIsTakenUpToWhatIsDue() {
        Fake f = new Fake();
        f.wallet = new BigDecimal("15.00");
        Map<String, Object> q = new CheckoutQuoteService(f).quote(SALON, body(CLIENT, null));

        assertThat((BigDecimal) q.get("due")).isEqualByComparingTo("25.00");
        assertThat((List<Map<String, Object>>) q.get("payments"))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.get("method")).isEqualTo("WALLET");
                    assertThat((BigDecimal) p.get("amount")).isEqualByComparingTo("15.00");
                });

        f.wallet = new BigDecimal("100.00");
        Map<String, Object> all = new CheckoutQuoteService(f).quote(SALON, body(CLIENT, null));
        assertThat((BigDecimal) all.get("due")).isEqualByComparingTo("0");
    }

    @Test
    void aDepositAlreadyPaidComesOffTheBill() {
        Fake f = new Fake();
        f.deposit = new BigDecimal("12.00");
        Map<String, Object> q = new CheckoutQuoteService(f).quote(SALON, body(CLIENT, 99L));

        assertThat((BigDecimal) q.get("billDue")).isEqualByComparingTo("28.00");
        assertThat((BigDecimal) q.get("due")).isEqualByComparingTo("28.00");
    }

    @Test
    void pointsAreSuggestedNotSpentAndDebtIsNotAddedUnlessAsked() {
        Fake f = new Fake();
        f.points = 600; // worth 6.00
        f.debt = new BigDecimal("10.00");
        Map<String, Object> q = new CheckoutQuoteService(f).quote(SALON, body(CLIENT, null));

        assertThat((BigDecimal) q.get("due")).isEqualByComparingTo("40.00");
        assertThat((Map<String, Object>) q.get("pointsSuggestion")).containsEntry("points", 600L);
        assertThat((Map<String, Object>) q.get("debt")).containsEntry("included", false);
    }

    @Test
    void anotherSalonsClientIsRefused() {
        Fake f = new Fake();
        assertThatThrownBy(() -> new CheckoutQuoteService(f).quote(2, body(CLIENT, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Client not found");
    }
}

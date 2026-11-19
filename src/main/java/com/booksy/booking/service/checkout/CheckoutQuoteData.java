package com.booksy.booking.service.checkout;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * What the checkout quote needs to read, kept behind one seam so the pricing rules in
 * {@link CheckoutQuoteService} are plain logic (and tested as such).
 */
public interface CheckoutQuoteData {

    /** A package a client holds, with what is left on it. */
    record HeldPackage(long id, String name, Long serviceId, int sessionsLeft, int sessionsTotal, Instant expiresAt,
            Instant purchasedAt) {}

    /** A live membership with sessions this period; empty serviceIds = covers every service. */
    record HeldMembership(long id, String name, List<Long> serviceIds, int sessionsLeft, int sessionsTotal) {}

    /** The booking's promo code and whether the booking already holds a use of it. */
    record BookedPromo(String code, boolean reserved) {}

    boolean clientBelongsTo(int businessId, long clientId);

    boolean appointmentBelongsTo(int businessId, long appointmentId);

    /** The authoritative unit price (catalogue, product or the supplied one for ad-hoc lines). */
    BigDecimal unitPrice(int businessId, Map<String, Object> item);

    List<HeldPackage> packages(int businessId, long clientId);

    List<HeldMembership> memberships(int businessId, long clientId);

    BookedPromo bookedPromo(int businessId, List<Long> appointmentIds);

    BigDecimal promoDiscount(int businessId, BookedPromo promo, BigDecimal subtotal);

    BigDecimal depositPaid(int businessId, List<Long> appointmentIds);

    BigDecimal prepaidOnline(int businessId, List<Long> appointmentIds);

    /** Points spent at booking and not yet settled, as money. */
    BigDecimal bookedPointsValue(int businessId, List<Long> appointmentIds);

    BigDecimal walletCredit(long clientId);

    BigDecimal debt(long clientId);

    long pointsBalance(int businessId, long clientId);

    BigDecimal pointsWorth(long points);

    /** The card's spendable balance; throws a 400 when the code is unknown, another salon's or not active. */
    BigDecimal giftCardBalance(int businessId, String code);

    Instant now();
}

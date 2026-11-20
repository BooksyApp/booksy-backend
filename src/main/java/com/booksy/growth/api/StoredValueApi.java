package com.booksy.growth.api;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Value a customer has already paid for: gift cards and prepaid session packages
 * (memberships are the same thing — a bundle of sessions).
 *
 * The till could not take either. A salon could sell a package or hand over a gift card
 * and then had no way to accept it at checkout: the payment methods were commented out in
 * the manager app because nothing behind them existed. This is what they call.
 */
public interface StoredValueApi {

    /**
     * Spend {@code amount} from a gift card belonging to this business.
     *
     * @return the balance left on the card
     * @throws org.springframework.web.server.ResponseStatusException 404 unknown code,
     *         403 another business's card, 409 short, void or expired
     */
    BigDecimal redeemGiftCard(long businessId, String code, BigDecimal amount);

    /**
     * Spend one session from this client's oldest package that covers {@code serviceId}.
     *
     * @return the client_package id spent, or empty when they have no sessions left
     */
    Optional<Long> consumePackageSession(long clientId, Long serviceId);

    /**
     * Spend one session from an active membership of this client's that covers
     * {@code serviceId}, or apply its standing discount.
     *
     * @return the discount percent the membership grants (0 when it works by sessions
     *         only), or empty when the client has no membership covering that service
     */
    Optional<Integer> consumeMembershipBenefit(long clientId, Long serviceId);

    /** Sells a prepaid package at the till: the client gets its full session count. Returns the client_package id. */
    long sellPackage(long businessId, long clientId, long packageId);

    /** Enrols a client in a membership sold at the till. Returns the client_membership id. */
    long enrolInMembership(long clientId, long membershipId);

    /**
     * Issues a gift card sold at the till, to the client who bought it.
     *
     * @return the new card's code
     */
    String issueGiftCard(long businessId, Long clientId, BigDecimal amount);

    /**
     * FG-W6-05: issues a gift card paid for online and sent to someone else.
     *
     * @return the new card's id; read its code with {@link #giftCardCode(long)}
     */
    long issueOnlineGiftCard(long businessId, BigDecimal amount, String recipientEmail, long orderId);

    /** The code of a card by its id. */
    String giftCardCode(long giftCardId);

    /** Paying a booking from a gift card when it is made, not at the till. */
    BigDecimal requireUsableGiftCard(long businessId, String code);

    /** Takes what the card can cover, up to {@code max}; returns the amount taken. */
    BigDecimal chargeGiftCardUpTo(long businessId, String code, BigDecimal max);

    /** FG-W6-08: puts {@code amount} back on a gift card of this business; 404/403 when it is not theirs. */
    void refundGiftCard(long businessId, String code, BigDecimal amount);

    /** The customer's spendable cards at this salon — "My wallet". */
    java.util.List<String> spendableGiftCards(long businessId, String email);
}

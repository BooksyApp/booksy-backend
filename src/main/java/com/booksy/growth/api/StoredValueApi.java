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
}

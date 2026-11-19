package com.booksy.catalog.api;

/**
 * Published, in-process surface of the product/inventory part of the {@code catalog}
 * module — the only part another module (namely {@code booking}, when a sale line
 * item sells a product) may import (see {@code ModuleBoundariesTest}).
 */
public interface ProductApi {

    /**
     * Decrement stock by {@code quantity} for a sold product, clamped at 0. Never
     * throws and never fails the caller — a checkout must never fail because
     * inventory bookkeeping has a hiccup.
     */
    void decrementStock(long productId, int quantity);

    /**
     * Put stock back for a refunded product line (FG-W6-08). Unlike {@link #decrementStock}
     * this is not best-effort: a refund must not be recorded while its stock is not returned,
     * so a product that is not this business's throws and the refund rolls back.
     */
    void restoreStock(long businessId, long productId, int quantity);

    /**
     * Take out the product a sale's <em>services</em> consumed — the 60ml of tube stock a
     * colour gets through, as opposed to the bottle sold over the counter, which
     * {@link #decrementStock} already covered.
     *
     * <p>Same contract as above: never throws, never fails the caller. Stock going a
     * little stale is a nuisance; refusing a customer's money is a lost sale.
     */
    void consumeForSale(long businessId, long saleId);

    /**
     * FG-W6-09: takes a picked-up online order's product out of stock at the salon's default
     * location, with a stock movement that says why. Clamped at 0 like every sale; a product
     * that is not this business's throws, so the order is not marked picked up on a bad row.
     */
    void deductForPickup(long businessId, long productId, int quantity, String note);
}

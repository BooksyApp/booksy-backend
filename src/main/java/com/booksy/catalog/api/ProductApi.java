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
}

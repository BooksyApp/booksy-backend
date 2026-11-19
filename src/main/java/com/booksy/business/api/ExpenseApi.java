package com.booksy.business.api;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Records a salon expense (for example chair rent that was paid) in the expenses ledger, so it counts
 * in the profit and loss. Other modules call this instead of writing the expenses table.
 */
public interface ExpenseApi {

    /** Writes one expense for the business and returns its id. */
    long record(long businessId, ExpenseEntry entry);

    /** category is one of the expenses categories (for example RENT); paymentMethod is free text. */
    record ExpenseEntry(String category, String description, BigDecimal amount, LocalDate spentOn,
            String paymentMethod) {}
}

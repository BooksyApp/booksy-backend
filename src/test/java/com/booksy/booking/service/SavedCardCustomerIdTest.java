package com.booksy.booking.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;

/**
 * #108: where a customer's Stripe id is looked up.
 *
 * <p>Guards a bug that made saving a <em>first</em> card impossible for every account. The
 * id was read only from {@code customer_payment_methods}, which is empty until a card has
 * been saved — so {@code beginSetup} created a Stripe customer, discarded it, and
 * {@code confirmSetup} created a second one. The card belonged to the first, the ownership
 * check compared it against the second, and the save was rejected as "not yours".
 *
 * <p>Stripe is switched off throughout: these paths return before any call to it, which is
 * the point — the lookup that was broken never needed Stripe at all.
 */
class SavedCardCustomerIdTest {

    private JdbcTemplate jdbc;
    private PaymentService payments;
    private SavedCardService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        payments = mock(PaymentService.class);
        when(payments.isStripeEnabled()).thenReturn(false);
        svc = new SavedCardService(jdbc, payments, mock(PaymentSplitService.class));

        // The account behind the JWT. Matched on "SELECT id FROM users", which is a
        // different query from the "FROM users WHERE id" lookup under test.
        when(jdbc.query(contains("SELECT id FROM users"), any(ResultSetExtractor.class), eq("someone@example.com")))
                .thenReturn(7L);
        when(jdbc.queryForObject(contains("COUNT(*) FROM customer_payment_methods"), eq(Integer.class), anyLong()))
                .thenReturn(0);
    }

    /**
     * The stored id is used as-is. Before the fix this row was never consulted, because the
     * id was only ever kept on a saved card.
     */
    @Test
    @SuppressWarnings("unchecked")
    void reusesTheStripeCustomerStoredOnTheUser() {
        when(jdbc.query(contains("FROM users WHERE id"), any(ResultSetExtractor.class), anyLong()))
                .thenReturn("cus_stored");

        svc.confirmSetup("someone@example.com", "pm_123", false);

        // Saved against the stored customer, not a freshly minted one.
        verify(jdbc).update(contains("INSERT INTO customer_payment_methods"),
                eq(7L), eq("cus_stored"), eq("pm_123"), any(), any(), any(), any(), any());
        // And the older, card-derived lookup is not consulted once the user has one.
        verify(jdbc, never()).query(contains("FROM customer_payment_methods WHERE user_id"),
                any(ResultSetExtractor.class), anyLong());
    }

    /**
     * An account that saved a card before the column existed keeps the same Stripe
     * customer, and it is copied onto the user so the fallback is needed only once.
     */
    @Test
    @SuppressWarnings("unchecked")
    void fallsBackToAnExistingCardAndRemembersIt() {
        when(jdbc.query(contains("FROM users WHERE id"), any(ResultSetExtractor.class), anyLong()))
                .thenReturn(null);
        when(jdbc.query(contains("FROM customer_payment_methods WHERE user_id"),
                any(ResultSetExtractor.class), anyLong()))
                .thenReturn("cus_legacy");

        svc.confirmSetup("someone@example.com", "pm_456", false);

        verify(jdbc).update(contains("UPDATE users SET stripe_customer_id"), eq("cus_legacy"), eq(7L));
        verify(jdbc).update(contains("INSERT INTO customer_payment_methods"),
                eq(7L), eq("cus_legacy"), eq("pm_456"), any(), any(), any(), any(), any());
    }

    /**
     * With no payment provider configured the placeholder must not be written to the user:
     * a real deployment would later trust "mock-customer-7" as a Stripe id.
     */
    @Test
    @SuppressWarnings("unchecked")
    void doesNotStoreThePlaceholderWhenStripeIsOff() {
        when(jdbc.query(contains("FROM users WHERE id"), any(ResultSetExtractor.class), anyLong()))
                .thenReturn(null);
        when(jdbc.query(contains("FROM customer_payment_methods WHERE user_id"),
                any(ResultSetExtractor.class), anyLong()))
                .thenReturn(null);

        svc.confirmSetup("someone@example.com", "pm_789", false);

        verify(jdbc, never()).update(contains("UPDATE users SET stripe_customer_id"), any(), any());
    }
}

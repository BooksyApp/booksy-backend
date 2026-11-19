package com.booksy.platform.billing;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.platform.payments.billing.BillingProvider;

/**
 * In-memory provider for tests. Mimics the one property the domain relies on: a repeated
 * idempotency key returns the id of the first call instead of creating a second object.
 */
public class FakeBillingProvider implements BillingProvider {

    public boolean enabled = true;
    public final List<String> calls = new ArrayList<>();
    /** Everything the domain handed the provider inline, so tests can assert the exact amount. */
    public final List<OneOffCheckout> oneOffs = new ArrayList<>();
    public final List<SubscriptionCheckout> subscriptionCheckouts = new ArrayList<>();
    public final List<PriceChange> priceChanges = new ArrayList<>();

    public record PriceChange(String subscriptionId, RecurringPrice price, boolean prorate, Map<String, String> metadata) {}
    private final Map<String, String> byKey = new HashMap<>();
    private final AtomicInteger seq = new AtomicInteger();

    public long count(String prefix) {
        return calls.stream().filter(c -> c.startsWith(prefix)).count();
    }

    public void reset() {
        calls.clear();
        oneOffs.clear();
        subscriptionCheckouts.clear();
        priceChanges.clear();
        byKey.clear();
        enabled = true;
    }

    private String create(String kind, String key) {
        calls.add(kind);
        if (key != null && byKey.containsKey(key)) return byKey.get(key);
        String id = kind + "_" + seq.incrementAndGet();
        if (key != null) byKey.put(key, id);
        return id;
    }

    @Override public String id() { return "stripe"; }
    @Override public boolean enabled() { return enabled; }
    @Override public String createCustomer(CustomerSpec spec, String key) { return create("cus", key); }
    @Override public CheckoutLink createSubscriptionCheckout(SubscriptionCheckout r) { subscriptionCheckouts.add(r); return new CheckoutLink("cs_sub_" + seq.incrementAndGet(), "https://pay.test/sub"); }
    @Override public CheckoutLink createOneOffCheckout(OneOffCheckout r) { oneOffs.add(r); return new CheckoutLink("cs_" + seq.incrementAndGet(), "https://pay.test/one"); }
    @Override public SubscriptionInfo changeSubscriptionPrice(String id, RecurringPrice price, boolean prorate, Map<String, String> metadata) { calls.add("change"); priceChanges.add(new PriceChange(id, price, prorate, metadata)); return new SubscriptionInfo(id, "active", false); }
    @Override public SubscriptionInfo cancelSubscription(String id, boolean atEnd) { calls.add("cancel"); return new SubscriptionInfo(id, "active", atEnd); }
    @Override public SubscriptionInfo resumeSubscription(String id) { calls.add("resume"); return new SubscriptionInfo(id, "active", false); }
    @Override public String createInvoiceItem(String customer, BigDecimal amount, String currency, String description, Map<String, String> m, String key) { return create("ii", key); }
    @Override public String createStandaloneInvoice(String customer, String currency, int days, Map<String, String> m, String key) { return create("in", key); }
    @Override public String creditCustomerBalance(String customer, BigDecimal amount, String currency, String description, String key) { return create("bal", key); }
    @Override public String refund(String ref, BigDecimal amount, String key) { return create("re", key); }
    @Override public BillingEvent verifyAndParse(String payload, String sig) { throw new UnsupportedOperationException(); }
}

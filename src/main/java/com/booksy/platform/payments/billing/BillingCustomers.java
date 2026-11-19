package com.booksy.platform.payments.billing;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;


/**
 * One provider customer per salon, created on first need and reused by every billing flow
 * (subscription, packs, promotion, commission) so a salon gets one invoice and one card.
 */
@Service
@RequiredArgsConstructor
public class BillingCustomers {

    private final JdbcTemplate jdbc;
    private final BillingProvider provider;

    public String findCustomerId(long businessId) {
        List<String> ids = jdbc.queryForList(
                "SELECT provider_customer_id FROM business_billing_customers WHERE business_id = ? AND provider = ?",
                String.class, businessId, provider.id());
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** The salon's customer id, creating the provider customer the first time. */
    public String ensureCustomer(long businessId) {
        String existing = findCustomerId(businessId);
        if (existing != null) return existing;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT b.name, u.email FROM businesses b LEFT JOIN users u ON u.id = b.owner_id WHERE b.id = ?",
                businessId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Salon not found");
        String name = (String) rows.get(0).get("name");
        String email = (String) rows.get(0).get("email");
        String id = provider.createCustomer(
                new BillingProvider.CustomerSpec(email, name, Map.of("businessId", String.valueOf(businessId))),
                "billing-customer-" + businessId);
        // A concurrent request may have won; the idempotency key made both calls return the same id.
        jdbc.update("INSERT INTO business_billing_customers (business_id, provider, provider_customer_id) "
                + "VALUES (?, ?, ?) ON CONFLICT (business_id) DO NOTHING", businessId, provider.id(), id);
        return id;
    }

    /** The salon a provider customer belongs to, or null. */
    public Long businessForCustomer(String providerCustomerId) {
        if (providerCustomerId == null) return null;
        List<Long> ids = jdbc.queryForList(
                "SELECT business_id FROM business_billing_customers WHERE provider = ? AND provider_customer_id = ?",
                Long.class, provider.id(), providerCustomerId);
        return ids.isEmpty() ? null : ids.get(0);
    }
}

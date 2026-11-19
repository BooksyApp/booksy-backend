package com.booksy.subscription.service;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.platform.payments.billing.BillingCustomers;
import com.booksy.platform.payments.billing.BillingEvent;
import com.booksy.subscription.repository.BusinessSubscriptionRepository;

/** Local mirror of the provider's invoices for the hub's history; written by webhooks. */
@Service
@RequiredArgsConstructor
public class BillingInvoiceService {

    private final JdbcTemplate jdbc;
    private final BillingCustomers customers;
    private final BusinessSubscriptionRepository subscriptions;

    /** Idempotent upsert by provider invoice id. Never moves a PAID invoice back to OPEN. */
    public void upsert(BillingEvent.InvoiceData d) {
        if (d == null || d.invoiceId() == null) return;
        Long businessId = customers.businessForCustomer(d.customerId());
        if (businessId == null && d.subscriptionId() != null) {
            Optional<Long> viaSub = subscriptions.findByStripeSubscriptionId(d.subscriptionId())
                    .map(s -> s.getBusinessId());
            businessId = viaSub.orElse(null);
        }
        if (businessId == null) return;
        jdbc.update("INSERT INTO billing_invoices (business_id, provider, provider_invoice_id, number, status, "
                + "amount_due, amount_paid, currency, period_start, period_end, hosted_url, pdf_url, attempt_count, "
                + "created_at, paid_at) VALUES (?, 'stripe', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, NOW()), ?) "
                + "ON CONFLICT (provider_invoice_id) DO UPDATE SET "
                + "number = COALESCE(EXCLUDED.number, billing_invoices.number), "
                + "status = CASE WHEN billing_invoices.status = 'PAID' THEN 'PAID' ELSE EXCLUDED.status END, "
                + "amount_due = EXCLUDED.amount_due, amount_paid = GREATEST(EXCLUDED.amount_paid, billing_invoices.amount_paid), "
                + "hosted_url = COALESCE(EXCLUDED.hosted_url, billing_invoices.hosted_url), "
                + "pdf_url = COALESCE(EXCLUDED.pdf_url, billing_invoices.pdf_url), "
                + "attempt_count = GREATEST(EXCLUDED.attempt_count, billing_invoices.attempt_count), "
                + "paid_at = COALESCE(EXCLUDED.paid_at, billing_invoices.paid_at), updated_at = NOW()",
                businessId, d.invoiceId(), d.number(), d.status(), d.amountDue(), d.amountPaid(),
                d.currency().isEmpty() ? "EUR" : d.currency(), ts(d.periodStart()), ts(d.periodEnd()),
                d.hostedUrl(), d.pdfUrl(), d.attemptCount(), ts(d.createdAt()), ts(d.paidAt()));
    }

    public List<Map<String, Object>> list(long businessId) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT public_id, number, status, amount_due, amount_paid, currency, period_start, period_end, "
                + "hosted_url, pdf_url, created_at, paid_at FROM billing_invoices WHERE business_id = ? "
                + "ORDER BY created_at DESC LIMIT 100", businessId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", String.valueOf(r.get("public_id")));
            m.put("number", r.get("number"));
            m.put("status", r.get("status"));
            m.put("amountDue", r.get("amount_due"));
            m.put("amountPaid", r.get("amount_paid"));
            m.put("currency", r.get("currency"));
            m.put("periodStart", str(r.get("period_start")));
            m.put("periodEnd", str(r.get("period_end")));
            m.put("hostedUrl", r.get("hosted_url"));
            m.put("pdfUrl", r.get("pdf_url"));
            m.put("createdAt", str(r.get("created_at")));
            m.put("paidAt", str(r.get("paid_at")));
            out.add(m);
        }
        return out;
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }
}

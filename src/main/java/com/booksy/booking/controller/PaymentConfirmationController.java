package com.booksy.booking.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.*;

import com.booksy.util.MoneyUtils;

/**
 * Payment confirmation endpoint — processes a payment and creates a sale record.
 *
 * POST /api/payment-confirmation
 *
 * This replaces the payment-service for the core "confirm payment" flow in the
 * admin dashboard (SalesPage). It creates a sale, and optionally updates the
 * related appointment's payment_status to PAID.
 */
@RestController
@Slf4j
@RequestMapping("/api/payment-confirmation")
public class PaymentConfirmationController {

    private final JdbcTemplate jdbc;

    public PaymentConfirmationController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> confirmPayment(@RequestBody Map<String, Object> body) {
        int businessId = toInt(body.get("businessId"));
        if (businessId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessId is required");

        // #56: the sale total is computed server-side. For any line item that names a
        // catalog service, its unit price is the authoritative `services.price` for
        // this business — the client-supplied unitPrice is ignored (a caller could
        // otherwise post unitPrice=0 and record a paid-for-nothing sale). Ad-hoc items
        // with no serviceId keep the supplied price but are clamped to >= 0.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) body.getOrDefault("items", List.of());

        BigDecimal subtotal = BigDecimal.ZERO;
        for (Map<String, Object> item : items) {
            item.put("_resolvedUnitPrice", resolveUnitPrice(businessId, item));
            int qty = Math.max(1, toInt(item.get("quantity")));
            subtotal = subtotal.add(((BigDecimal) item.get("_resolvedUnitPrice")).multiply(BigDecimal.valueOf(qty)));
        }
        subtotal = subtotal.setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);

        // A discount cannot be negative or exceed the subtotal; a tip cannot be negative.
        BigDecimal discountAmount = clampNonNegative(MoneyUtils.toBigDecimal(body.get("discountAmount")));
        if (discountAmount.compareTo(subtotal) > 0) discountAmount = subtotal;
        BigDecimal tipAmount = clampNonNegative(MoneyUtils.toBigDecimal(body.get("tipAmount")));
        BigDecimal total = subtotal.subtract(discountAmount).add(tipAmount).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);

        LocalDateTime now = LocalDateTime.now();
        java.sql.Date saleDate = java.sql.Date.valueOf(LocalDate.now());
        java.sql.Time saleTime = java.sql.Time.valueOf(LocalTime.now());

        // sales / sale_items are Flyway-managed (V1__baseline.sql).
        Long saleId;
        try {
            saleId = jdbc.queryForObject(
                    "INSERT INTO sales (business_id, staff_id, client_id, client_name, client_phone, client_email, " +
                    "sale_date, sale_time, subtotal, discount_amount, discount_percent, tip_amount, tip_percent, " +
                    "total, payment_method, payment_amount, change_amount, split_cash_amount, split_card_amount, " +
                    "status, notes, bill_number, bill_id, created_at, updated_at) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'COMPLETED',?,?,?,?,?) RETURNING id",
                    Long.class,
                    businessId, toIntOrNull(body.get("staffId")), toIntOrNull(body.get("clientId")),
                    body.get("clientName"), body.get("clientPhone"), body.get("clientEmail"),
                    saleDate, saleTime, subtotal, discountAmount,
                    MoneyUtils.toBigDecimal(body.get("discountPercent")), tipAmount,
                    MoneyUtils.toBigDecimal(body.get("tipPercent")), total,
                    body.getOrDefault("paymentMethod", "CASH").toString(),
                    MoneyUtils.toBigDecimalOrNull(body.get("paymentAmount")), MoneyUtils.toBigDecimalOrNull(body.get("changeAmount")),
                    MoneyUtils.toBigDecimalOrNull(body.get("splitCashAmount")), MoneyUtils.toBigDecimalOrNull(body.get("splitCardAmount")),
                    body.get("notes"),
                    "BILL-" + System.currentTimeMillis(), UUID.randomUUID().toString(),
                    Timestamp.valueOf(now), Timestamp.valueOf(now));
        } catch (Exception e) {
            log.error("Failed to record sale", e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to record sale");
        }

        if (saleId == null) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to record sale");

        // Insert line items (using the server-resolved unit price, not the client's).
        for (Map<String, Object> item : items) {
            BigDecimal unitPrice = (BigDecimal) item.get("_resolvedUnitPrice");
            int qty = Math.max(1, toInt(item.get("quantity")));
            BigDecimal totalPrice = unitPrice.multiply(BigDecimal.valueOf(qty)).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
            try {
                jdbc.update(
                        "INSERT INTO sale_items (sale_id, service_id, service_name, service_type, quantity, unit_price, total_price, duration, notes) " +
                        "VALUES (?,?,?,?,?,?,?,?,?)",
                        saleId, toIntOrNull(item.get("serviceId")),
                        item.get("serviceName"), item.getOrDefault("serviceType", "SERVICE"),
                        qty, unitPrice, totalPrice,
                        item.get("duration"), item.get("notes"));
            } catch (Exception ignored) { /* non-fatal */ }
        }

        // If appointmentId provided, update appointment payment_status to PAID
        boolean appointmentUpdated = false;
        Object aptIdRaw = body.get("appointmentId");
        if (aptIdRaw != null) {
            int appointmentId = toInt(aptIdRaw);
            if (appointmentId > 0) {
                try {
                    // Scope to the confirmed (owned) business so an owner cannot flip
                    // another tenant's appointment to PAID/COMPLETED via a foreign appointmentId.
                    int rows = jdbc.update(
                            "UPDATE appointments SET payment_status = 'PAID', status = 'COMPLETED', updated_at = ? WHERE id = ? AND business_id = ?",
                            Timestamp.valueOf(now), appointmentId, businessId);
                    appointmentUpdated = rows > 0;
                } catch (Exception ignored) { /* non-fatal */ }
            }
        }

        // Build response matching PaymentConfirmationResponse interface
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("saleId", saleId);
        response.put("businessId", businessId);
        response.put("totalAmount", total);
        response.put("commissions", List.of()); // No commission calculation without payment-service
        response.put("appointmentUpdated", appointmentUpdated);
        response.put("message", "Payment processed successfully");
        return response;
    }


    /** Authoritative unit price for a line item: the catalog price when it names a service. */
    private BigDecimal resolveUnitPrice(int businessId, Map<String, Object> item) {
        Integer serviceId = toIntOrNull(item.get("serviceId"));
        if (serviceId != null) {
            try {
                BigDecimal catalogPrice = jdbc.queryForObject(
                        "SELECT price FROM services WHERE id = ? AND business_id = ?",
                        BigDecimal.class, serviceId, businessId);
                if (catalogPrice != null) {
                    return catalogPrice.setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
                }
            } catch (org.springframework.dao.EmptyResultDataAccessException notThisBusiness) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "Service " + serviceId + " does not belong to business " + businessId);
            } catch (Exception e) {
                log.warn("Could not resolve catalog price for service {} — falling back to supplied price", serviceId);
            }
        }
        return clampNonNegative(MoneyUtils.toBigDecimal(item.get("unitPrice")));
    }

    private static BigDecimal clampNonNegative(BigDecimal v) {
        return v == null || v.signum() < 0 ? BigDecimal.ZERO.setScale(MoneyUtils.SCALE) : v;
    }

    private int toInt(Object v) {
        if (v == null) return 0;
        if (v instanceof Number) return ((Number) v).intValue();
        try { return Integer.parseInt(v.toString()); } catch (NumberFormatException e) { return 0; }
    }

    private Integer toIntOrNull(Object v) {
        if (v == null) return null;
        int i = toInt(v);
        return i == 0 ? null : i;
    }


}

package com.booksy.booking.service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.api.CommissionApi;
import com.booksy.util.MoneyUtils;

/**
 * #72: the payment-confirmation flow behind
 * {@link com.booksy.booking.controller.PaymentConfirmationController}.
 *
 * Creates a sale (+ line items) with server-computed totals from catalog prices (#56),
 * records commissions (#59), optionally marks the linked appointment PAID, and is
 * idempotent on {@code Idempotency-Key} (#61).
 *
 * <p>The request stays a raw {@code Map}: two tests drive this via a Map and assert on
 * the exact {@code INSERT INTO sales} argument positions, and the #56/#61 guarantees
 * are subtle — a DTO migration is a separate, test-heavy change.
 */
@Service
@Slf4j
public class PaymentConfirmationService {

    private final JdbcTemplate jdbc;
    private final CommissionApi commissionApi;
    private final WalkInAppointmentLinker appointmentLinker;   // #38

    private final com.booksy.growth.api.PromoApi promoApi;   // #303
    private final com.booksy.growth.api.StoredValueApi storedValue;   // gift cards, packages

    public PaymentConfirmationService(JdbcTemplate jdbc, CommissionApi commissionApi,
            WalkInAppointmentLinker appointmentLinker, com.booksy.growth.api.PromoApi promoApi,
            com.booksy.growth.api.StoredValueApi storedValue) {
        this.jdbc = jdbc;
        this.commissionApi = commissionApi;
        this.appointmentLinker = appointmentLinker;
        this.promoApi = promoApi;
        this.storedValue = storedValue;
    }

    @Transactional
    public Map<String, Object> confirmPayment(Map<String, Object> body, String idempotencyKeyHeader) {
        int businessId = toInt(body.get("businessId"));
        if (businessId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessId is required");

        // #262: if this is tied to an appointment that's already PAID, refuse — a second
        // confirmPayment would record another sale and double-charge. Idempotency-key
        // replays are handled separately below (#61); this catches a fresh call.
        Integer apptId = toIntOrNull(body.get("appointmentId"));
        if (apptId != null) {
            String status = jdbc.query(
                    "SELECT payment_status FROM appointments WHERE id = ? AND business_id = ?",
                    rs -> rs.next() ? rs.getString(1) : null, apptId, businessId);
            if ("PAID".equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Appointment " + apptId + " is already paid");
            }
        }

        // #61: replay protection. First request for a key claims the row; a replay finds
        // it already there and returns the same sale instead of recording a second one.
        String idemKey = idempotencyKeyHeader != null && !idempotencyKeyHeader.isBlank()
                ? idempotencyKeyHeader.trim()
                : Objects.toString(body.get("idempotencyKey"), null);
        if (idemKey != null && !idemKey.isBlank()) {
            int claimed = jdbc.update(
                    "INSERT INTO payment_confirmations (idempotency_key, business_id) VALUES (?, ?) " +
                    "ON CONFLICT (idempotency_key) DO NOTHING", idemKey, businessId);
            if (claimed == 0) {
                Map<String, Object> prior = jdbc.queryForMap(
                        "SELECT sale_id, total_amount, business_id FROM payment_confirmations WHERE idempotency_key = ?",
                        idemKey);
                Map<String, Object> replay = new LinkedHashMap<>();
                replay.put("saleId", prior.get("sale_id"));
                replay.put("businessId", prior.get("business_id"));
                replay.put("totalAmount", prior.get("total_amount"));
                replay.put("commissions", List.of());
                replay.put("appointmentUpdated", false);
                replay.put("message", "Payment already processed (idempotent replay)");
                return replay;
            }
        }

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

        // #303: promo codes could be created in the manager app and attached to a booking,
        // but nothing ever applied one — PromoApi shipped with the comment "not wired into
        // the sale path yet". So a customer entering a code paid full price and the code's
        // usage counter never moved. A code sent with the payment wins over a manual
        // discountAmount: it is the specific, auditable one.
        String promoCode = body.get("promoCode") == null ? null : String.valueOf(body.get("promoCode")).trim();
        if (promoCode != null && !promoCode.isEmpty()) {
            // An invalid code must fail the payment rather than silently charge full price:
            // the customer was told the code applies, and the salon needs to know it did not.
            discountAmount = promoApi.discountFor(businessId, promoCode, subtotal);
        }

        if (discountAmount.compareTo(subtotal) > 0) discountAmount = subtotal;
        BigDecimal tipAmount = clampNonNegative(MoneyUtils.toBigDecimal(body.get("tipAmount")));
        // What the sale itself is worth after the discount. `total` adds the tip on top;
        // the tip is the staff member's own money and is never a commissionable base, so
        // the two must not be confused (#34).
        BigDecimal netSale = subtotal.subtract(discountAmount).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        BigDecimal total = netSale.add(tipAmount).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);

        LocalDateTime now = LocalDateTime.now();
        java.sql.Date saleDate = java.sql.Date.valueOf(LocalDate.now());
        java.sql.Time saleTime = java.sql.Time.valueOf(LocalTime.now());

        // #38: the sales row had no appointment_id at all, so every POS checkout wrote
        // NULL and the dashboard's Overview revenue tile — which reads sales joined to
        // appointments — stayed at 0 for any business using this flow. A walk-in has no
        // appointment to point at, so create the same lightweight one SalesService has
        // created since #458 rather than leaving the two sale paths structurally different.
        Integer bodyAppointmentId = toIntOrNull(body.get("appointmentId"));
        Integer saleStaffIdForLink = toIntOrNull(body.get("staffId"));
        Long linkedAppointmentId = bodyAppointmentId != null ? bodyAppointmentId.longValue() : null;
        if (linkedAppointmentId == null && saleStaffIdForLink != null) {
            Map<String, Object> firstItem = items.isEmpty() ? Map.of() : items.get(0);
            int durationMinutes = items.stream()
                    .mapToInt(it -> parseDurationMinutes(Objects.toString(it.get("duration"), null)))
                    .sum();
            try {
                linkedAppointmentId = appointmentLinker.tryCreateLinkedAppointment(
                        businessId, saleStaffIdForLink, toIntOrNull(body.get("clientId")),
                        Objects.toString(body.get("clientName"), null),
                        Objects.toString(body.get("clientPhone"), null),
                        Objects.toString(body.get("clientEmail"), null),
                        toIntOrNull(firstItem.get("serviceId")),
                        Objects.toString(firstItem.get("serviceName"), null),
                        durationMinutes, saleDate.toString(), saleTime.toString(), total);
            } catch (Exception e) {
                // A sale must still be recorded even if the convenience link fails.
                log.warn("Walk-in appointment link failed for business {}: {}", businessId, e.toString());
                linkedAppointmentId = null;
            }
        }

        // sales / sale_items are Flyway-managed (V1__baseline.sql).
        Long saleId;
        try {
            saleId = jdbc.queryForObject(
                    "INSERT INTO sales (business_id, staff_id, client_id, client_name, client_phone, client_email, " +
                    "sale_date, sale_time, subtotal, discount_amount, discount_percent, tip_amount, tip_percent, " +
                    "total, payment_method, payment_amount, change_amount, split_cash_amount, split_card_amount, " +
                    "status, notes, bill_number, bill_id, created_at, updated_at, appointment_id) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'COMPLETED',?,?,?,?,?,?) RETURNING id",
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
                    Timestamp.valueOf(now), Timestamp.valueOf(now), linkedAppointmentId);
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
            // #206: a line-item write failure means the sale total won't match its
            // items — fail the whole confirmation (the @Transactional rolls back the sale).
            jdbc.update(
                    "INSERT INTO sale_items (sale_id, service_id, service_name, service_type, quantity, unit_price, total_price, duration, notes) " +
                    "VALUES (?,?,?,?,?,?,?,?,?)",
                    saleId, toIntOrNull(item.get("serviceId")),
                    item.get("serviceName"), item.getOrDefault("serviceType", "SERVICE"),
                    qty, unitPrice, totalPrice,
                    item.get("duration"), item.get("notes"));
        }

        // #59: apply commission_rules to the sold lines and record commissions rows.
        Long apptIdForCommission = toIntOrNull(body.get("appointmentId")) == null ? null
                : toIntOrNull(body.get("appointmentId")).longValue();
        Long saleStaffId = toIntOrNull(body.get("staffId")) == null ? null
                : toIntOrNull(body.get("staffId")).longValue();
        if (promoCode != null && !promoCode.isEmpty()) {
            promoApi.markUsed(businessId, promoCode);
        }

        // Stored value the customer already paid for. Taken after the sale row exists so
        // it is never spent against a sale that failed to record, and inside the same
        // transaction so a card that cannot cover the total takes the whole thing down
        // rather than leaving a sale marked paid with nothing behind it.
        String method = String.valueOf(body.getOrDefault("paymentMethod", "CASH"));
        if ("GIFT_CARD".equals(method)) {
            Object code = body.get("giftCardCode");
            if (code == null || String.valueOf(code).isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "giftCardCode is required to take payment by gift card");
            }
            BigDecimal remaining = storedValue.redeemGiftCard(businessId, String.valueOf(code).trim(), total);
            log.info("Sale {} paid by gift card, {} left on the card", saleId, remaining);
        } else if ("PACKAGE".equals(method) || "MEMBERSHIP".equals(method)) {
            Integer clientId = toIntOrNull(body.get("clientId"));
            if (clientId == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "A client is required to take payment from a package");
            }
            Long serviceId = items.isEmpty() ? null : toLongOrNull(items.get(0).get("serviceId"));
            if (storedValue.consumePackageSession(clientId, serviceId).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This client has no sessions left on a package covering that service");
            }
        }

        // #34: commissions are owed on the discounted sale, not the gross line amount.
        // Share the discount across lines pro-rata by gross amount so each line's
        // commissionable base is its net total. Rounding residue goes on the last nonzero
        // line so the bases sum to exactly `netSale`.
        //
        // Prorate against `netSale`, never `total`: `total` includes the tip, so scaling
        // by total/subtotal credited the tip as commissionable revenue. On subtotal 100,
        // discount 20, tip 10 that produced a base of 90 instead of 80 — the very
        // overpayment this issue is about, surviving in the tipped case.
        List<SaleCommissionLines.Gross> grossLines = new ArrayList<>();
        for (Map<String, Object> item : items) {
            Integer sid = toIntOrNull(item.get("serviceId"));
            int q = Math.max(1, toInt(item.get("quantity")));
            grossLines.add(new SaleCommissionLines.Gross(saleStaffId,
                    sid == null ? null : sid.longValue(),
                    Objects.toString(item.get("serviceType"), null),
                    ((BigDecimal) item.get("_resolvedUnitPrice")).multiply(BigDecimal.valueOf(q))));
        }
        List<CommissionApi.SaleLine> commissionLines =
                SaleCommissionLines.prorate(grossLines, subtotal, netSale);
        int commissionsWritten = 0;
        try { commissionsWritten = commissionApi.recordSaleCommissions(businessId, saleId, apptIdForCommission, commissionLines); }
        catch (Exception e) { log.warn("Commission recording failed for sale {}: {}", saleId, e.toString()); }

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
        response.put("commissions", Map.of("count", commissionsWritten));
        response.put("appointmentUpdated", appointmentUpdated);
        response.put("message", "Payment processed successfully");

        // Record the result against the idempotency key so a replay returns this sale.
        if (idemKey != null && !idemKey.isBlank()) {
            jdbc.update("UPDATE payment_confirmations SET sale_id = ?, total_amount = ? WHERE idempotency_key = ?",
                    saleId, total, idemKey);
        }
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

    private Long toLongOrNull(Object v) {
        Integer i = toIntOrNull(v);
        return i == null ? null : i.longValue();
    }

    private Integer toIntOrNull(Object v) {
        if (v == null) return null;
        int i = toInt(v);
        return i == 0 ? null : i;
    }

    /** #38: "45 min" / "1h 30m" / "30" → minutes. 0 when nothing parses. */
    private static int parseDurationMinutes(String duration) {
        if (duration == null || duration.isBlank()) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(\\d+)\\s*h|(\\d+)\\s*m|(\\d+)").matcher(duration.toLowerCase());
        int minutes = 0;
        while (m.find()) {
            if (m.group(1) != null) minutes += Integer.parseInt(m.group(1)) * 60;
            else if (m.group(2) != null) minutes += Integer.parseInt(m.group(2));
            else if (m.group(3) != null) minutes += Integer.parseInt(m.group(3));
        }
        return minutes;
    }
}

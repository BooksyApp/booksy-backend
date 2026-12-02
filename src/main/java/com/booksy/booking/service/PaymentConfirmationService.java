package com.booksy.booking.service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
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
import com.booksy.platform.money.TaxService;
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
    private final com.booksy.platform.money.TaxService taxService;

    private final com.booksy.growth.api.PromoApi promoApi;   // #303
    private final com.booksy.growth.api.StoredValueApi storedValue;   // gift cards, packages
    private final com.booksy.growth.api.LoyaltyApi loyaltyApi;   // points and the stamp card

    // Optional so the tests that build this by hand need not pass it; present in the app.
    private com.booksy.catalog.api.ProductApi productApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setProductApi(com.booksy.catalog.api.ProductApi productApi) {
        this.productApi = productApi;
    }

    private final ClientBalanceService clientBalances;
    private com.booksy.payment.api.WalletApi walletApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWalletApi(com.booksy.payment.api.WalletApi walletApi) {
        this.walletApi = walletApi;
    }

    public PaymentConfirmationService(JdbcTemplate jdbc, CommissionApi commissionApi,
            WalkInAppointmentLinker appointmentLinker, com.booksy.growth.api.PromoApi promoApi,
            com.booksy.growth.api.StoredValueApi storedValue,
            com.booksy.growth.api.LoyaltyApi loyaltyApi,
            com.booksy.platform.money.TaxService taxService, ClientBalanceService clientBalances) {
        this.clientBalances = clientBalances;
        this.taxService = taxService;
        this.jdbc = jdbc;
        this.commissionApi = commissionApi;
        this.appointmentLinker = appointmentLinker;
        this.promoApi = promoApi;
        this.storedValue = storedValue;
        this.loyaltyApi = loyaltyApi;
    }

    /** table is one of two constants passed above, never user input. */
    private void requireOwned(String table, Integer id, int businessId, String notFound) {
        if (id == null || id <= 0) return;
        Integer owner = jdbc.query("SELECT business_id FROM " + table + " WHERE id = ?",
                rs -> rs.next() ? (Integer) rs.getInt(1) : null, id);
        if (owner == null || owner != businessId) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, notFound);
        }
    }

    @Transactional
    public Map<String, Object> confirmPayment(Map<String, Object> rawBody, String idempotencyKeyHeader) {
        // The client sends the booking's public UUID; resolve it ONCE and work with the
        // internal id below. A missing/blank value stays absent, as before.
        Map<String, Object> body = new java.util.HashMap<>(rawBody);
        // One visit, one ticket: the till may name every appointment it settles
        // (appointmentIds), the old single appointmentId still works, and when both are
        // sent they are united. The first one is the "primary" the single-appointment
        // logic below keys off (sales.appointment_id, the promo it was booked with).
        BookingRefsImpl refs = new BookingRefsImpl(jdbc);
        java.util.LinkedHashSet<Long> visitIds = new java.util.LinkedHashSet<>();
        Object rawRef = rawBody.get("appointmentId");
        if (rawRef != null && !rawRef.toString().isBlank()) {
            visitIds.add(refs.resolve(rawRef.toString()));
        }
        if (rawBody.get("appointmentIds") instanceof List<?> rawIds) {
            for (Object ref : rawIds) {
                if (ref != null && !ref.toString().isBlank()) visitIds.add(refs.resolve(ref.toString()));
            }
        }
        body.remove("appointmentId");
        body.remove("appointmentIds");
        if (!visitIds.isEmpty()) {
            body.put("appointmentId", visitIds.iterator().next());
        }
        final List<Long> apptIds = new ArrayList<>(visitIds);
        int businessId = toInt(body.get("businessId"));
        if (businessId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessId is required");

        // #262: if this is tied to an appointment that's already PAID, refuse — a second
        // confirmPayment would record another sale and double-charge. Idempotency-key
        // replays are handled separately below (#61); this catches a fresh call.
        Integer apptId = toIntOrNull(body.get("appointmentId"));
        // The stylist credited and the client named on the sale must be this salon's too:
        // otherwise a sale could pay commission to another salon's stylist or earn loyalty
        // points for another salon's client.
        requireOwned("staff", toIntOrNull(body.get("staffId")), businessId, "Staff member not found");
        requireOwned("clients", toIntOrNull(body.get("clientId")), businessId, "Client not found");
        // The booking must belong to the salon taking the money. The tenant check sees only
        // businessId, so a salon could ring up another salon's booking under its own id and
        // book revenue (and stylist commission) against a visit that was never theirs.
        for (Long id : apptIds) {
            Integer owner = jdbc.query("SELECT business_id FROM appointments WHERE id = ?",
                    rs -> rs.next() ? (Integer) rs.getInt(1) : null, id);
            if (owner == null || owner != businessId) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Appointment not found");
            }
        }
        // A visit that has not happened yet cannot be checked out: it marked the booking
        // COMPLETED weeks ahead, so the customer saw "Completed" (and could review it) for a
        // visit they had not had. Product decision 2026-11-13: take payment on the day; until
        // then the salon can reschedule or cancel.
        for (Long id : apptIds) {
            java.time.LocalDate visitDay = jdbc.query("SELECT appointment_date FROM appointments WHERE id = ?",
                    rs -> rs.next() && rs.getDate(1) != null ? rs.getDate(1).toLocalDate() : null, id);
            java.time.LocalDate salonToday = java.time.LocalDate.now(salonZone(businessId));
            if (visitDay != null && visitDay.isAfter(salonToday)) {
                // V-05: a stable code ("visitDate" says which day) so the apps show their own wording.
                throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                        "This visit is on " + visitDay + ". Take payment on the day of the visit, "
                                + "or reschedule or cancel it.", "VISIT_NOT_TODAY");
            }
        }
        for (Long id : apptIds) {
            String status = jdbc.query(
                    "SELECT payment_status FROM appointments WHERE id = ? AND business_id = ?",
                    rs -> rs.next() ? rs.getString(1) : null, id, businessId);
            if ("PAID".equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Appointment " + id + " is already paid");
            }
            // A cancelled service of a part-cancelled visit is not on the ticket. Only
            // enforced for a visit ticket: a lone booking behaves as it always has.
            if (apptIds.size() > 1) {
                String lifecycle = jdbc.query(
                        "SELECT status FROM appointments WHERE id = ? AND business_id = ?",
                        rs -> rs.next() ? rs.getString(1) : null, id, businessId);
                if ("CANCELLED".equalsIgnoreCase(lifecycle)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Appointment " + id + " is cancelled and cannot be on the ticket");
                }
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
        // The code the customer booked with. The till never sent it, so a booking the
        // customer saw at 42.50 was charged 50.00 and the code never counted as used.
        String[] booked = null;
        for (Long id : apptIds) {
            String[] row = jdbc.query(
                    "SELECT promo_code, promo_reserved FROM appointments WHERE id = ? AND business_id = ?",
                    rs -> rs.next() ? new String[] {rs.getString(1), String.valueOf(rs.getBoolean(2))} : null,
                    id, businessId);
            if (booked == null || (booked[0] == null && row != null && row[0] != null)) booked = row;
        }
        if ((promoCode == null || promoCode.isEmpty()) && booked != null) {
            promoCode = booked[0];
        }
        // The booking already holds a use of this code (taken when it was made): apply the
        // promised discount without checking the limit again, and do not count it twice.
        final boolean promoReservedByBooking = promoCode != null && booked != null
                && "true".equals(booked[1]) && promoCode.equalsIgnoreCase(booked[0]);
        if (promoCode != null && !promoCode.isEmpty()) {
            // An invalid code must fail the payment rather than silently charge full price:
            // the customer was told the code applies, and the salon needs to know it did not.
            discountAmount = promoReservedByBooking
                    ? promoApi.discountForReserved(businessId, promoCode, subtotal)
                    : promoApi.discountFor(businessId, promoCode, subtotal);
        }

        if (discountAmount.compareTo(subtotal) > 0) discountAmount = subtotal;
        BigDecimal tipAmount = clampNonNegative(MoneyUtils.toBigDecimal(body.get("tipAmount")));
        // What the sale itself is worth after the discount. `total` adds the tip on top;
        // the tip is the staff member's own money and is never a commissionable base, so
        // the two must not be confused (#34).
        BigDecimal netSale = subtotal.subtract(discountAmount).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        BigDecimal total = netSale.add(tipAmount).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);

        // A free service earned on a loyalty card brings in no money, so it is recorded as a
        // discount and the sale's total leaves it out — it showed as 50.00 of revenue that
        // was never taken. The stylist's commission still follows the service (netSale and
        // the commission lines below are unchanged).
        BigDecimal rewardCovered = BigDecimal.ZERO;
        for (Map<String, Object> item : items) {
            if ("VISIT_REWARD".equals(String.valueOf(item.get("coveredBy")))) {
                int q = Math.max(1, toInt(item.get("quantity")));
                rewardCovered = rewardCovered.add(((BigDecimal) item.get("_resolvedUnitPrice")).multiply(BigDecimal.valueOf(q)));
            }
        }
        BigDecimal recordedDiscount = discountAmount.add(rewardCovered);
        BigDecimal recordedTotal = total.subtract(rewardCovered).max(BigDecimal.ZERO);

        LocalDateTime now = LocalDateTime.now();
        // The salon's own clock: the server runs UTC, so a sale rung up at 10:30 in Warsaw
        // was listed at 09:30, and one at 01:00 in Baku landed on the previous day's takings.
        java.time.LocalDateTime salonNow = LocalDateTime.now(salonZone(businessId));
        java.sql.Date saleDate = java.sql.Date.valueOf(salonNow.toLocalDate());
        java.sql.Time saleTime = java.sql.Time.valueOf(salonNow.toLocalTime().withNano(0));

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
        // VAT, frozen onto the sale, and the drawer this cash belongs to. Same treatment as
        // the walk-in till: the two paths that create a sale must not disagree about what
        // was charged.
        TaxService.TaxProfile confirmProfile = taxService.profileFor(businessId);
        TaxService.TaxSplit confirmTax = TaxService.split(
                total.subtract(tipAmount != null ? tipAmount : java.math.BigDecimal.ZERO),
                confirmProfile.ratePercent(), confirmProfile.pricesIncludeTax());
        Long drawerSessionId = jdbc.query(
                "SELECT id FROM cash_drawer_sessions WHERE business_id = ? AND status = 'OPEN' "
                + "ORDER BY opened_at DESC LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, businessId);

        try {
            saleId = jdbc.queryForObject(
                    "INSERT INTO sales (business_id, staff_id, client_id, client_name, client_phone, client_email, " +
                    "sale_date, sale_time, subtotal, discount_amount, discount_percent, tip_amount, tip_percent, " +
                    "total, payment_method, payment_amount, change_amount, split_cash_amount, split_card_amount, " +
                    "status, notes, bill_number, bill_id, created_at, updated_at, appointment_id, " +
                    "tax_amount, tax_rate, drawer_session_id) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,'COMPLETED',?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class,
                    businessId, toIntOrNull(body.get("staffId")), toIntOrNull(body.get("clientId")),
                    body.get("clientName"), body.get("clientPhone"), body.get("clientEmail"),
                    saleDate, saleTime, subtotal, recordedDiscount,
                    MoneyUtils.toBigDecimal(body.get("discountPercent")), tipAmount,
                    MoneyUtils.toBigDecimal(body.get("tipPercent")), recordedTotal,
                    headlineMethod(body, total),
                    MoneyUtils.toBigDecimalOrNull(body.get("paymentAmount")), MoneyUtils.toBigDecimalOrNull(body.get("changeAmount")),
                    MoneyUtils.toBigDecimalOrNull(body.get("splitCashAmount")), MoneyUtils.toBigDecimalOrNull(body.get("splitCardAmount")),
                    body.get("notes"),
                    "BILL-" + System.currentTimeMillis(), UUID.randomUUID().toString(),
                    Timestamp.valueOf(now), Timestamp.valueOf(now), linkedAppointmentId,
                    confirmTax.tax(), confirmTax.ratePercent(), drawerSessionId);
        } catch (Exception e) {
            log.error("Failed to record sale", e);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to record sale");
        }

        if (saleId == null) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to record sale");

        // Every appointment this ticket settles (sales.appointment_id holds only the first).
        for (Long linkedId : apptIds) {
            jdbc.update("INSERT INTO sale_appointments (sale_id, appointment_id) VALUES (?,?) ON CONFLICT DO NOTHING",
                    saleId, linkedId);
        }

        // The tip belongs to whoever did the work, not to the salon. A cash tip is already
        // in their hand out of the drawer, so it is settled on the spot; a card tip arrived
        // with the payment and is owed at payroll.
        Long tipStaffId = toLongOrNull(body.get("staffId"));
        if (tipAmount != null && tipAmount.signum() > 0 && tipStaffId != null) {
            String tender = String.valueOf(body.getOrDefault("paymentMethod", "CASH"));
            boolean cashTip = "CASH".equalsIgnoreCase(tender);
            jdbc.update(
                    "INSERT INTO sale_tips (business_id, sale_id, booking_id, staff_id, amount, method, paid_out, paid_out_at) "
                    + "VALUES (?,?,?,?,?,?,?, CASE WHEN ? THEN NOW() ELSE NULL END)",
                    businessId, saleId, linkedAppointmentId, tipStaffId, tipAmount,
                    cashTip ? "CASH" : "CARD", cashTip, cashTip);
        }

        // Insert line items (using the server-resolved unit price, not the client's).
        for (Map<String, Object> item : items) {
            BigDecimal unitPrice = (BigDecimal) item.get("_resolvedUnitPrice");
            int qty = Math.max(1, toInt(item.get("quantity")));
            BigDecimal totalPrice = unitPrice.multiply(BigDecimal.valueOf(qty)).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
            // #206: a line-item write failure means the sale total won't match its
            // items — fail the whole confirmation (the @Transactional rolls back the sale).
            jdbc.update(
                    "INSERT INTO sale_items (sale_id, service_id, service_name, service_type, quantity, "
                    + "unit_price, total_price, duration, notes, covered_by, membership_id, gift_card_amount, "
                    + "appointment_id) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    // A product line carries its shelf item in productId, not serviceId. Without
                    // it the line lost its product, so a refund could not put the stock back.
                    saleId, toIntOrNull(item.get("serviceId") != null || !"PRODUCT".equalsIgnoreCase(String.valueOf(item.get("serviceType")))
                            ? item.get("serviceId") : item.get("productId")),
                    item.get("serviceName"), item.getOrDefault("serviceType", "SERVICE"),
                    qty, unitPrice, totalPrice,
                    item.get("duration"), item.get("notes"),
                    // Which benefit paid for this line, when one did. A basket can mix
                    // "free on the membership" with "80 on the card", and the receipt has
                    // to say which line was which.
                    item.get("coveredBy"),
                    toLongOrNull(item.get("membershipId")),
                    MoneyUtils.toBigDecimalOrNull(item.get("giftCardAmount")),
                    lineAppointment(item, refs, apptIds));
        }

        // #59: apply commission_rules to the sold lines and record commissions rows.
        Long apptIdForCommission = toIntOrNull(body.get("appointmentId")) == null ? null
                : toIntOrNull(body.get("appointmentId")).longValue();
        Long saleStaffId = toIntOrNull(body.get("staffId")) == null ? null
                : toIntOrNull(body.get("staffId")).longValue();
        if (promoCode != null && !promoCode.isEmpty() && !promoReservedByBooking) {
            promoApi.markUsed(businessId, promoCode);
        }

        // Stored value the customer already paid for. Taken after the sale row exists so
        // it is never spent against a sale that failed to record, and inside the same
        // transaction so a card that cannot cover the total takes the whole thing down
        // rather than leaving a sale marked paid with nothing behind it.
        Integer clientIdForBenefits = toIntOrNull(body.get("clientId"));

        // Line-level benefits first: a membership, a package or an earned free service
        // pays for one line, not for the bill. They are consumed before the tenders are
        // checked, because what they cover is already off the amount left to pay.
        for (Map<String, Object> item : items) {
            String coveredBy = item.get("coveredBy") == null ? null : String.valueOf(item.get("coveredBy"));
            if (coveredBy == null || coveredBy.isBlank()) continue;
            if (clientIdForBenefits == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Pick the client before using a membership, package or reward");
            }
            Long serviceId = toLongOrNull(item.get("serviceId"));
            switch (coveredBy) {
                case "PACKAGE" -> {
                    if (storedValue.consumePackageSession(clientIdForBenefits, serviceId).isEmpty()) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "This client has no sessions left on a package covering "
                                + item.getOrDefault("serviceName", "that service"));
                    }
                }
                case "MEMBERSHIP" -> {
                    if (storedValue.consumeMembershipBenefit(clientIdForBenefits, serviceId).isEmpty()) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "This client's membership does not cover "
                                + item.getOrDefault("serviceName", "that service"));
                    }
                }
                case "VISIT_REWARD" -> {
                    if (!loyaltyApi.consumeVisitReward(businessId, clientIdForBenefits)) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT,
                                "This client has no free service earned yet");
                    }
                }
                default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Unknown coveredBy: " + coveredBy);
            }
        }

        // Tenders. A bill is rarely one method: 20 left on a gift card and 80 in cash is
        // two rows, and the sum has to be the total or the till is out.
        List<Map<String, Object>> tenders = readTenders(body, total);
        // Paid online from a gift card when the booking was made (V114). It has to be on
        // this bill — otherwise the till charges the client a second time for the same visit.
        BigDecimal prepaidAvailable = BigDecimal.ZERO;
        java.util.Map<Long, BigDecimal> prepaidByAppt = new java.util.LinkedHashMap<>();
        for (Long id : apptIds) {
            BigDecimal queried = jdbc.queryForObject(
                    "SELECT COALESCE(SUM(p.amount), 0) FROM appointment_prepayments p "
                            + "JOIN appointments a ON a.id = p.appointment_id "
                            + "WHERE p.appointment_id = ? AND a.business_id = ? "
                            + "AND p.refunded_at IS NULL AND p.settled_sale_id IS NULL",
                    BigDecimal.class, id, businessId);
            BigDecimal one = queried == null ? BigDecimal.ZERO : queried;
            prepaidByAppt.put(id, one);
            prepaidAvailable = prepaidAvailable.add(one);
        }
        BigDecimal prepaidTendered = tenders.stream()
                .filter(t -> "PREPAID".equals(String.valueOf(t.get("method"))))
                .map(t -> MoneyUtils.toBigDecimal(t.get("amount")))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (prepaidAvailable.signum() > 0 && prepaidTendered.signum() == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This booking was already paid "
                    + prepaidAvailable + " online by gift card — take only the rest.");
        }
        if (prepaidTendered.compareTo(prepaidAvailable) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Only " + prepaidAvailable + " was paid online for this booking.");
        }
        BigDecimal tendered = BigDecimal.ZERO;
        // Money actually paid, for earning points: what was settled in points earns none.
        BigDecimal paidInPoints = BigDecimal.ZERO;
        for (Map<String, Object> tender : tenders) {
            String tMethod = String.valueOf(tender.getOrDefault("method", "CASH"));
            BigDecimal amount = MoneyUtils.toBigDecimal(tender.get("amount"));
            if (amount.signum() < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A payment cannot be negative");
            }
            String reference = tender.get("reference") == null ? null : String.valueOf(tender.get("reference"));

            if ("GIFT_CARD".equals(tMethod)) {
                Object code = tender.get("giftCardCode") != null ? tender.get("giftCardCode") : reference;
                if (code == null || String.valueOf(code).isBlank()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "giftCardCode is required to take payment by gift card");
                }
                // Only the part the card is covering. Passing the whole total was why a
                // card with 20 on it could not be used against an 80 bill at all.
                BigDecimal left = storedValue.redeemGiftCard(businessId, String.valueOf(code).trim(), amount);
                reference = String.valueOf(code).trim();
                log.info("Sale {} took {} from gift card, {} left", saleId, amount, left);
            } else if ("PREPAID".equals(tMethod)) {
                // The visit's prepayments, appointment by appointment; the last one takes
                // whatever is left so nothing of this tender is refunded by mistake.
                BigDecimal toSettle = amount;
                int n = 0;
                for (Map.Entry<Long, BigDecimal> e : prepaidByAppt.entrySet()) {
                    n++;
                    BigDecimal take = n == prepaidByAppt.size() ? toSettle : toSettle.min(e.getValue());
                    if (take.signum() > 0 || n == prepaidByAppt.size()) settlePrepayments(e.getKey(), saleId, take);
                    toSettle = toSettle.subtract(take).max(BigDecimal.ZERO);
                }
                reference = "Paid online by gift card";
            } else if ("WALLET".equals(tMethod)) {
                // FG-W6-06: the client's prepaid wallet. Never below zero: spendCredit locks the client
                // and refuses more than the credit; only "leave a shortfall" (recordDebt) goes negative.
                if (clientIdForBenefits == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Pick the client before paying from their wallet");
                }
                if (amount.signum() > 0) {
                    clientBalances.spendCredit(businessId, clientIdForBenefits, amount, saleId, null);
                }
                reference = "Wallet";
            } else if ("BOOQI_WALLET".equals(tMethod)) {
                // The customer's booqi-wide wallet, authorised by the one-time code they showed. It is
                // debited inside this transaction, so a failure later in the confirmation gives it back.
                if (walletApi == null || !walletApi.isEnabled()) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
                }
                if (amount.signum() > 0) {
                    com.booksy.payment.api.WalletApi.PosCharge charge = walletApi.chargeByCode(
                            businessId, reference, amount, "pos-sale:" + saleId);
                    walletApi.attachSale(charge.txnId(), saleId);
                    reference = "WALLET:" + charge.txnId();
                }
            } else if ("POINTS".equals(tMethod)) {
                if (clientIdForBenefits == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Pick the client before paying with points");
                }
                long points = tender.get("points") == null ? 0L
                        : Long.parseLong(String.valueOf(tender.get("points")).trim());
                // creditPoints ignores a negative amount, so spending used to take nothing off
                // the balance — the same points could pay again and again. redeem checks the
                // balance and records the spend; and the money they cover is the server's
                // rate, not whatever amount the till sent with them.
                BigDecimal worth = loyaltyApi.redeemPoints(businessId, clientIdForBenefits, points);
                if (amount.compareTo(worth) > 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            points + " points are worth " + worth + ", not " + amount);
                }
                reference = points + " points";
                paidInPoints = paidInPoints.add(amount);
            }
            tendered = tendered.add(amount);

            jdbc.update("INSERT INTO sale_payments (sale_id, method, amount, reference) VALUES (?,?,?,?)",
                    saleId, tMethod, amount, reference);
        }

        // What the benefits covered is not tendered, so the two only have to agree on the
        // part that was actually charged.
        BigDecimal coveredByBenefits = BigDecimal.ZERO;
        for (Map<String, Object> item : items) {
            Object coveredBy = item.get("coveredBy");
            if (coveredBy != null && !String.valueOf(coveredBy).isBlank()) {
                int q = Math.max(1, toInt(item.get("quantity")));
                coveredByBenefits = coveredByBenefits.add(
                        ((BigDecimal) item.get("_resolvedUnitPrice")).multiply(BigDecimal.valueOf(q)));
            }
        }
        /*
         * A deposit already taken is money this bill must not ask for twice.
         *
         * The booking flow charges a percentage through Stripe and writes it to
         * `appointments.deposit_amount` / `deposit_paid`, and the till never read either —
         * so a customer who paid 30% up front was charged the full price again at the
         * counter, and the salon had no way to notice. Subtracted from what is due, not
         * from the sale: the sale is still worth what the services cost, and the deposit
         * is one of the ways it was paid.
         */
        BigDecimal depositPaid = BigDecimal.ZERO;
        List<Long> depositFrom = apptIds.isEmpty() && linkedAppointmentId != null
                ? List.of(linkedAppointmentId) : apptIds;
        for (Long depositApptId : depositFrom) {
            try {
                BigDecimal taken = jdbc.queryForObject(
                        "SELECT COALESCE(deposit_amount, 0) FROM appointments "
                        + "WHERE id = ? AND business_id = ? AND deposit_paid = true",
                        BigDecimal.class, depositApptId, businessId);
                if (taken != null) depositPaid = depositPaid.add(taken.max(BigDecimal.ZERO));
            } catch (org.springframework.dao.EmptyResultDataAccessException noDeposit) {
                // No deposit on this booking, which is the normal case.
            } catch (Exception e) {
                // Never at the cost of the sale: a failed lookup means the customer pays
                // the full amount here, which is recoverable. Refusing the payment is not.
                log.warn("Could not read deposit for appointment {}: {}", depositApptId, e.toString());
            }
        }

        // UX-26: points the customer spent when booking. They already left the balance then,
        // so here they are only recorded as a POINTS payment and taken off what is due. The
        // conditional update claims them exactly once: a second checkout, a retry or a
        // cancelled booking finds nothing to claim and the points are never spent twice.
        BigDecimal reservedPointsCovered = BigDecimal.ZERO;
        for (Long pointsApptId : apptIds) {
            long[] held = jdbc.query(
                    "SELECT points_reserved, (points_value * 100)::BIGINT FROM appointments "
                    + "WHERE id = ? AND business_id = ? AND points_reserved > 0 "
                    + "AND NOT points_settled AND NOT points_released",
                    rs -> rs.next() ? new long[] {rs.getLong(1), rs.getLong(2)} : null,
                    pointsApptId, businessId);
            if (held != null && held[0] > 0) {
                int claimed = jdbc.update(
                        "UPDATE appointments SET points_settled = TRUE WHERE id = ? AND business_id = ? "
                        + "AND points_reserved > 0 AND NOT points_settled AND NOT points_released",
                        pointsApptId, businessId);
                if (claimed == 1) {
                    BigDecimal stillOwed = total.subtract(coveredByBenefits).subtract(depositPaid)
                            .subtract(reservedPointsCovered).max(BigDecimal.ZERO);
                    BigDecimal heldValue = BigDecimal.valueOf(held[1], 2);
                    BigDecimal covered = heldValue.min(stillOwed);
                    reservedPointsCovered = reservedPointsCovered.add(covered);
                    // The bill came to less than the points were worth (a price change since
                    // booking): the unused part goes back rather than being lost.
                    long unused = held[0] - covered.movePointRight(2).longValue();
                    if (unused > 0 && clientIdForBenefits != null) {
                        loyaltyApi.creditPoints(businessId, clientIdForBenefits, unused, "RELEASE_BOOKING");
                    } else if (unused > 0) {
                        Long owner = linkedClientId(pointsApptId.intValue(), businessId);
                        if (owner != null) loyaltyApi.creditPoints(businessId, owner, unused, "RELEASE_BOOKING");
                    }
                    if (covered.signum() > 0) {
                        jdbc.update("INSERT INTO sale_payments (sale_id, method, amount, reference) VALUES (?,?,?,?)",
                                saleId, "POINTS", covered,
                                covered.movePointRight(2).longValue() + " points (spent at booking)");
                    }
                }
            }
        }

        BigDecimal due = total.subtract(coveredByBenefits).subtract(depositPaid)
                .subtract(reservedPointsCovered).max(BigDecimal.ZERO);
        // The checkout quote's bill (CheckoutQuoteService.billDue): the sale re-prices it and
        // refuses one that changed in between (a package used elsewhere, a price edit), so
        // the cashier never takes an amount the screen did not show.
        if (body.get("quoteBillDue") != null) {
            BigDecimal quoted = MoneyUtils.toBigDecimal(body.get("quoteBillDue"));
            if (quoted != null && quoted.subtract(due).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "The bill changed since it was priced (" + quoted + " → " + due + "). Refresh the checkout.");
            }
        }
        // FG-W6-07: the rest of a bill may stay unpaid, but only on a client's account. The
        // rest becomes a balance on the client card and is settled on a later visit.
        BigDecimal balanceOwed = due.subtract(tendered);
        boolean leaveBalance = "true".equals(String.valueOf(body.get("leaveBalance")));
        if (balanceOwed.compareTo(new BigDecimal("0.01")) > 0 && leaveBalance && clientIdForBenefits != null) {
            // allowed: a partly paid bill; the shortfall is recorded below once the sale exists
        } else if (tendered.subtract(due).abs().compareTo(new BigDecimal("0.01")) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Payments add up to " + tendered + " but " + due + " is due"
                    + (depositPaid.signum() > 0 ? " (" + depositPaid + " deposit already paid)" : ""));
        }
        if (balanceOwed.compareTo(new BigDecimal("0.01")) <= 0) balanceOwed = BigDecimal.ZERO;

        // Recorded as a tender of its own, so the sale's payments add up to its total and
        // the day's takings are not short by every deposit collected.
        if (depositPaid.signum() > 0) {
            try {
                jdbc.update(
                        "INSERT INTO sale_payments (sale_id, method, amount, reference) "
                        + "VALUES (?, 'CARD_TERMINAL', ?, ?)",
                        saleId, depositPaid, "deposit:" + linkedAppointmentId);
            } catch (Exception e) {
                log.warn("Could not record deposit tender on sale {}: {}", saleId, e.toString());
            }
        }

        // Points: LoyaltyApi.earnForSale existed and nothing called it, so no client ever
        // earned a point while the apps told them they would. Earned on what was paid in
        // money (points spent on this bill earn nothing), once the sale is real.
        Long earner = clientIdForBenefits != null ? Long.valueOf(clientIdForBenefits)
                : linkedClientId(toIntOrNull(body.get("appointmentId")), businessId);
        // UI2-WEBB-039: selling a gift card / membership earns no points and no stamp (the money is
        // earned when the card is spent on a service); a mixed bill still earns.
        boolean onlyStoredValue = !items.isEmpty() && items.stream().allMatch(it -> {
            BigDecimal ga = MoneyUtils.toBigDecimalOrNull(it.get("giftCardAmount"));
            return toLongOrNull(it.get("membershipId")) != null || toLongOrNull(it.get("packageId")) != null || (ga != null && ga.signum() > 0);
        });
        if (earner != null && earner > 0 && !onlyStoredValue) {
            try {
                long earned = loyaltyApi.earnForSale(businessId, earner, tendered.subtract(paidInPoints), saleId,
                        toIntOrNull(body.get("appointmentId")) == null ? null
                                : toIntOrNull(body.get("appointmentId")).longValue());
                if (earned > 0) log.info("Sale {} earned client {} {} points", saleId, earner, earned);
            } catch (Exception e) {
                log.warn("Could not award loyalty points for sale {}: {}", saleId, e.toString());
            }
        }

        if (balanceOwed.signum() > 0) {
            clientBalances.recordDebt(businessId, clientIdForBenefits, saleId, balanceOwed);
        }

        // The stamp card: this visit counts, and it counts once, after the sale is real — and
        // only when something was paid. The free visit a card gave used to stamp the card
        // again, so it paid out a third of the next reward on its own.
        if (clientIdForBenefits != null && tendered.signum() > 0 && !onlyStoredValue) {
            try {
                loyaltyApi.recordVisit(businessId, clientIdForBenefits);
            } catch (Exception e) {
                log.warn("Could not record loyalty visit for sale {}: {}", saleId, e.toString());
            }
        }

        // Memberships and gift cards sold on this bill. Done after payment, so nobody is
        // enrolled in a plan the till failed to take money for.
        for (Map<String, Object> item : items) {
            Long membershipId = toLongOrNull(item.get("membershipId"));
            if (membershipId != null) {
                if (clientIdForBenefits == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Pick the client before selling a membership");
                }
                storedValue.enrolInMembership(clientIdForBenefits, membershipId);
            }
            Long packageId = toLongOrNull(item.get("packageId"));
            if (packageId != null) {
                if (clientIdForBenefits == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "Pick the client before selling a package");
                }
                storedValue.sellPackage(businessId, clientIdForBenefits, packageId);
            }
            BigDecimal cardAmount = MoneyUtils.toBigDecimalOrNull(item.get("giftCardAmount"));
            if (cardAmount != null && cardAmount.signum() > 0) {
                String code = storedValue.issueGiftCard(businessId,
                        clientIdForBenefits == null ? null : clientIdForBenefits.longValue(), cardAmount);
                log.info("Sale {} issued gift card {}", saleId, code);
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
            Long lineApptId = lineAppointment(item, refs, apptIds);
            Long lineStaff = lineApptId == null ? null : jdbc.query(
                    "SELECT staff_id FROM appointments WHERE id = ? AND business_id = ?",
                    rs -> rs.next() && rs.getObject(1) != null ? rs.getLong(1) : null, lineApptId, businessId);
            grossLines.add(new SaleCommissionLines.Gross(lineStaff != null ? lineStaff : saleStaffId,
                    sid == null ? null : sid.longValue(),
                    Objects.toString(item.get("serviceType"), null),
                    ((BigDecimal) item.get("_resolvedUnitPrice")).multiply(BigDecimal.valueOf(q))));
        }
        // Selling a gift card earns nothing: the stylist is paid when the card is spent on a
        // service. Commissioning both paid twice on the same money. Dropped after prorating
        // so the other lines keep exactly the share of the discount they had.
        List<CommissionApi.SaleLine> commissionLines =
                SaleCommissionLines.prorate(grossLines, subtotal, netSale).stream()
                        .filter(l -> !"GIFT_CARD".equalsIgnoreCase(l.category()))
                        .toList();
        int commissionsWritten = 0;
        try { commissionsWritten = commissionApi.recordSaleCommissions(businessId, saleId, apptIdForCommission, commissionLines); }
        catch (Exception e) { log.warn("Commission recording failed for sale {}: {}", saleId, e.toString()); }

        // Retail lines come off the shelf. Inventory said "selling a product decrements its
        // stock", but the till never offered products and this path never touched stock.
        if (productApi != null) {
            for (Map<String, Object> item : items) {
                Integer pid = toIntOrNull(item.get("productId"));
                if (pid != null) {
                    try {
                        productApi.decrementStock(pid.longValue(), Math.max(1, toInt(item.get("quantity"))));
                    } catch (Exception e) {
                        log.warn("Stock not decremented for product {} on sale {}: {}", pid, saleId, e.toString());
                    }
                }
            }
        }

        // Every appointment on the ticket goes PAID/COMPLETED, exactly as a lone one does.
        boolean appointmentUpdated = false;
        for (Long id : apptIds) {
            try {
                // Scope to the confirmed (owned) business so an owner cannot flip
                // another tenant's appointment to PAID/COMPLETED via a foreign appointmentId.
                int rows = jdbc.update(
                        "UPDATE appointments SET payment_status = 'PAID', status = 'COMPLETED', updated_at = ? WHERE id = ? AND business_id = ?",
                        Timestamp.valueOf(now), id, businessId);
                appointmentUpdated = appointmentUpdated || rows > 0;
            } catch (Exception ignored) { /* non-fatal */ }
        }
        // A FROM / RANGE visit was booked at its minimum; what the till charged is its price now,
        // so revenue reports and staff targets (which read appointments.price) see the real sale.
        List<VariablePriceSettlement.Line> soldLines = new ArrayList<>();
        for (Map<String, Object> item : items) {
            Long sid = toLongOrNull(item.get("serviceId"));
            int q = Math.max(1, toInt(item.get("quantity")));
            soldLines.add(new VariablePriceSettlement.Line(lineAppointment(item, refs, apptIds), sid,
                    Objects.toString(item.get("serviceType"), null),
                    ((BigDecimal) item.get("_resolvedUnitPrice")).multiply(BigDecimal.valueOf(q))));
        }
        VariablePriceSettlement.syncFinalPrices(jdbc, businessId, apptIds, soldLines);

        // Build response matching PaymentConfirmationResponse interface
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("saleId", saleId);
        response.put("businessId", businessId);
        response.put("totalAmount", recordedTotal);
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

    /**
     * The appointment a ticket line belongs to: the line's own {@code appointmentId} when it
     * names one of the appointments on this ticket (public id or internal), else none.
     */
    private Long lineAppointment(Map<String, Object> item, BookingRefsImpl refs, List<Long> apptIds) {
        Object ref = item.get("appointmentId");
        if (ref == null || ref.toString().isBlank() || apptIds.isEmpty()) return null;
        try {
            Long id = refs.resolve(ref.toString());
            return apptIds.contains(id) ? id : null;
        } catch (ResponseStatusException e) {
            return null;
        }
    }

    /** The same authoritative unit price, for the checkout quote (CheckoutQuoteService). */
    public BigDecimal unitPriceFor(int businessId, Map<String, Object> item) {
        return resolveUnitPrice(businessId, item);
    }

    /** Authoritative unit price for a line item: the catalog price when it names a service. */
    private BigDecimal resolveUnitPrice(int businessId, Map<String, Object> item) {
        // A retail product: priced from the salon's own catalogue, never from what the till
        // sent — the same rule services follow (#56).
        Integer productId = toIntOrNull(item.get("productId"));
        if (productId != null) {
            BigDecimal productPrice = jdbc.query(
                    "SELECT price FROM products WHERE id = ? AND business_id = ? AND COALESCE(is_active, true)",
                    rs -> rs.next() ? rs.getBigDecimal(1) : null, productId, businessId);
            if (productPrice == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Product " + productId + " is not sold by this salon");
            }
            return productPrice.setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        }
        Integer serviceId = toIntOrNull(item.get("serviceId"));
        if (serviceId != null) {
            try {
                // The catalog price with the salon's own offer applied, so the counter
                // charges what the app advertised.
                BigDecimal catalogPrice = jdbc.queryForObject(
                        "SELECT " + com.booksy.platform.pricing.ServicePricing.PAYABLE_PRICE_UNALIASED
                                + " FROM services WHERE id = ? AND business_id = ?",
                        BigDecimal.class, serviceId, businessId);
                // A FROM / RANGE price is only the minimum: the final one is known when the work is
                // done, so the salon's entered price is the sale (the till warns outside the range).
                if (item.get("unitPrice") != null && isVariablePrice(priceTypeOf(businessId, serviceId))) {
                    return clampNonNegative(MoneyUtils.toBigDecimal(item.get("unitPrice")))
                            .setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
                }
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

    private String priceTypeOf(int businessId, int serviceId) {
        try {
            return jdbc.query("SELECT price_type FROM services WHERE id = ? AND business_id = ?",
                    rs -> rs.next() ? rs.getString(1) : null, serviceId, businessId);
        } catch (Exception e) {
            return null;   // unknown: priced as before, from the catalogue
        }
    }

    /** FROM / RANGE: the catalogue price is a minimum, not the price. */
    static boolean isVariablePrice(Object priceType) {
        return priceType != null && ("FROM".equalsIgnoreCase(priceType.toString())
                || "RANGE".equalsIgnoreCase(priceType.toString()));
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

    /**
     * The tenders on a bill, from either shape of request.
     *
     * New callers send {@code payments: [{method, amount, ...}]}. The old ones send a
     * single {@code paymentMethod} with an optional cash/card split, and those tills are
     * still in the field — so that shape is translated here rather than broken.
     */
    /**
     * The sale takes {@code amount} of what was paid online for this booking. Rows are
     * consumed oldest first; if the bill came out lower than what was paid (a discount at
     * the till), the part not used goes back on the card it came from.
     */
    private void settlePrepayments(long appointmentId, long saleId, BigDecimal amount) {
        BigDecimal left = amount;
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT id, gift_card_code, amount FROM appointment_prepayments "
                        + "WHERE appointment_id = ? AND refunded_at IS NULL AND settled_sale_id IS NULL "
                        + "ORDER BY id FOR UPDATE", appointmentId)) {
            long id = ((Number) row.get("id")).longValue();
            BigDecimal rowAmount = (BigDecimal) row.get("amount");
            String code = String.valueOf(row.get("gift_card_code"));
            if (left.compareTo(rowAmount) >= 0) {
                jdbc.update("UPDATE appointment_prepayments SET settled_sale_id = ? WHERE id = ?", saleId, id);
                left = left.subtract(rowAmount);
            } else {
                BigDecimal unused = rowAmount.subtract(left);
                if (left.signum() > 0) {
                    jdbc.update("UPDATE appointment_prepayments SET amount = ?, settled_sale_id = ? WHERE id = ?",
                            left, saleId, id);
                    jdbc.update("INSERT INTO appointment_prepayments (appointment_id, gift_card_code, amount, refunded_at) "
                            + "VALUES (?,?,?,NOW())", appointmentId, code, unused);
                } else {
                    jdbc.update("UPDATE appointment_prepayments SET refunded_at = NOW() WHERE id = ?", id);
                }
                Long cardBusinessId = jdbc.queryForObject(
                        "SELECT business_id FROM appointments WHERE id = ?", Long.class, appointmentId);
                storedValue.refundGiftCard(cardBusinessId, code, unused);
                left = BigDecimal.ZERO;
            }
        }
    }

    /** The client on the booking this sale settles, when the till did not pick one. */
    private Long linkedClientId(Integer appointmentId, int businessId) {
        if (appointmentId == null) return null;
        return jdbc.query("SELECT client_id FROM appointments WHERE id = ? AND business_id = ?",
                rs -> rs.next() && rs.getObject(1) != null ? rs.getLong(1) : null, appointmentId, businessId);
    }

    private java.time.ZoneId salonZone(int businessId) {
        try {
            String tz = jdbc.query("SELECT timezone FROM businesses WHERE id = ?",
                    rs -> rs.next() ? rs.getString(1) : null, businessId);
            return tz == null || tz.isBlank() ? java.time.ZoneId.of("UTC") : java.time.ZoneId.of(tz);
        } catch (Exception e) {
            return java.time.ZoneId.of("UTC");
        }
    }

    /**
     * The one method a sale is listed under. It was whatever the till's mode said — "cash"
     * — even when the bill was settled from a gift card online plus cash, so the day's
     * "Cash" total included money that never went near the drawer. Taken from the tenders:
     * one method is that method, more than one is SPLIT.
     */
    private String headlineMethod(Map<String, Object> body, BigDecimal total) {
        String fallback = String.valueOf(normaliseMethod(body.getOrDefault("paymentMethod", "CASH")));
        try {
            java.util.Set<String> methods = new java.util.LinkedHashSet<>();
            for (Map<String, Object> t : readTenders(body, total)) {
                if (MoneyUtils.toBigDecimal(t.get("amount")).signum() > 0) {
                    methods.add(String.valueOf(t.getOrDefault("method", "CASH")));
                }
            }
            if (methods.size() == 1) return methods.iterator().next();
            if (methods.size() > 1) return "SPLIT";
        } catch (Exception ignored) {
            // Fall back to what the till said.
        }
        return fallback;
    }

    /**
     * "CARD" is what a caller naturally sends for a card payment, but the ledger knows it as
     * CARD_TERMINAL; it used to fail the whole sale with "data integrity violation".
     */
    private static Object normaliseMethod(Object method) {
        return method != null && "CARD".equalsIgnoreCase(String.valueOf(method).trim()) ? "CARD_TERMINAL" : method;
    }

    private List<Map<String, Object>> readTenders(Map<String, Object> body, BigDecimal total) {
        Object raw = body.get("payments");
        if (raw instanceof List<?> list && !list.isEmpty()) {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> m) {
                    Map<String, Object> row = new java.util.LinkedHashMap<>();
                    m.forEach((k, v) -> row.put(String.valueOf(k), v));
                    row.put("method", normaliseMethod(row.get("method")));
                    out.add(row);
                }
            }
            return out;
        }

        // FG-W6-07: an explicit empty list with leaveBalance means nothing was paid at the till;
        // the whole bill goes on the client's balance. Without this the fallback below would book
        // the full total as cash.
        if (raw instanceof List<?> emptyList && emptyList.isEmpty()
                && "true".equals(String.valueOf(body.get("leaveBalance")))) {
            return new ArrayList<>();
        }

        String method = String.valueOf(normaliseMethod(body.getOrDefault("paymentMethod", "CASH")));
        List<Map<String, Object>> out = new ArrayList<>();
        if ("SPLIT".equals(method)) {
            BigDecimal cash = MoneyUtils.toBigDecimal(body.get("splitCashAmount"));
            BigDecimal card = MoneyUtils.toBigDecimal(body.get("splitCardAmount"));
            if (cash.signum() > 0) out.add(Map.of("method", "CASH", "amount", cash));
            if (card.signum() > 0) out.add(Map.of("method", "CARD_TERMINAL", "amount", card));
            return out;
        }
        // PACKAGE and MEMBERSHIP as a whole-bill method are line benefits, not tenders:
        // the caller marked no line, so treat the bill as covered and take no money.
        if ("PACKAGE".equals(method) || "MEMBERSHIP".equals(method)) return out;

        // One method for what is left once the benefits have covered their lines. It took
        // the whole total, so a haircut marked "Free (earned)" was refused with "Payments add
        // up to 50.00 but 0.00 is due" — and a fully covered bill takes no money at all.
        BigDecimal covered = BigDecimal.ZERO;
        Object rawItems = body.get("items");
        if (rawItems instanceof List<?> lines) {
            for (Object o : lines) {
                if (o instanceof Map<?, ?> line && line.get("coveredBy") != null
                        && !String.valueOf(line.get("coveredBy")).isBlank()
                        && line.get("_resolvedUnitPrice") instanceof BigDecimal unit) {
                    int q = Math.max(1, toInt(line.get("quantity")));
                    covered = covered.add(unit.multiply(BigDecimal.valueOf(q)));
                }
            }
        }
        BigDecimal remaining = total.subtract(covered).max(BigDecimal.ZERO);
        if (remaining.signum() == 0) return out;

        Map<String, Object> single = new java.util.LinkedHashMap<>();
        single.put("method", method);
        single.put("amount", remaining);
        if (body.get("giftCardCode") != null) single.put("giftCardCode", body.get("giftCardCode"));
        out.add(single);
        return out;
    }
}

package com.booksy.booking.service;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.SaleItemRequest;
import com.booksy.booking.dto.SaleRequest;
import com.booksy.catalog.api.ProductApi;
import com.booksy.platform.money.TaxService;
import com.booksy.platform.web.IdempotencyGuard;
import com.booksy.platform.web.PageBounds;
import com.booksy.staff.api.StaffDirectoryApi;
import com.booksy.staff.api.StaffInfo;
import com.booksy.util.MoneyUtils;

/**
 * Sales reads/writes over the {@code sales} / {@code sale_items} tables — extracted
 * from {@code SalesController} (#72). Same SQL, same response shapes, same
 * idempotency + subtotal/discount/split validation as before.
 */
@Slf4j
@Service
public class SalesService {

    private final JdbcTemplate jdbc;
    private final IdempotencyGuard idempotency;   // #160
    private final RefundService refundService;    // #242
    private final WalkInAppointmentLinker appointmentLinker;   // #458
    private final ProductApi productApi;   // #290
    private final StaffDirectoryApi staffDirectory;   // #289: staffName on sales responses
    private final com.booksy.payment.api.CommissionApi commissionApi;   // #29
    private final TaxService taxService;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    public SalesService(JdbcTemplate jdbc, IdempotencyGuard idempotency, RefundService refundService,
            WalkInAppointmentLinker appointmentLinker, ProductApi productApi,
            StaffDirectoryApi staffDirectory, com.booksy.payment.api.CommissionApi commissionApi,
            TaxService taxService) {
        this.taxService = taxService;
        this.jdbc = jdbc;
        this.bookingRefs = new BookingRefsImpl(jdbc);
        this.idempotency = idempotency;
        this.refundService = refundService;
        this.appointmentLinker = appointmentLinker;
        this.productApi = productApi;
        this.staffDirectory = staffDirectory;
        this.commissionApi = commissionApi;
    }

    // ── list ─────────────────────────────────────────────────────────────

    public List<Map<String, Object>> listByBusiness(int businessId, LocalDate date,
            LocalDate startDate, LocalDate endDate, PageBounds page) {
        // #142: the sales table has existed since V1 — read it directly. A real DB
        // error must surface, not be swallowed by a second query against appointments.
        // #39: LEFT JOIN sale_items the same way getById does, so each sale carries its line items.
        LocalDate rangeStart = date != null ? date : startDate;
        LocalDate rangeEnd = date != null ? date : endDate;

        String sql = "SELECT s.id, s.business_id, s.staff_id, s.client_id, s.client_name, " +
                "s.client_phone, s.client_email, s.sale_date, s.sale_time, s.subtotal, " +
                "s.discount_amount, s.discount_percent, s.tip_amount, s.tip_percent, s.total, " +
                "s.payment_method, s.payment_amount, s.change_amount, " +
                "s.split_cash_amount, s.split_card_amount, s.status, s.notes, " +
                "s.bill_number, s.bill_id, s.appointment_id, s.created_at, " +
                "si.id AS item_id, si.service_id, si.service_name AS item_service_name, " +
                "si.service_type, si.quantity, si.unit_price, si.total_price, si.duration, si.notes AS item_notes, " +
                "si.appointment_id AS item_appointment_id " +
                "FROM sales s LEFT JOIN sale_items si ON si.sale_id = s.id WHERE s.business_id = ?";

        List<Object> params = new ArrayList<>();
        params.add(businessId);

        if (rangeStart != null && rangeEnd != null) {
            sql += " AND s.sale_date BETWEEN ? AND ?";
            params.add(rangeStart);
            params.add(rangeEnd);
        } else if (rangeStart != null) {
            sql += " AND s.sale_date >= ?";
            params.add(rangeStart);
        }

        sql += " ORDER BY s.sale_date DESC, s.sale_time DESC LIMIT ? OFFSET ?";   // #157
        params.add(page.limit());
        params.add(page.offset());

        List<Map<String, Object>> sales = jdbc.queryForList(sql, params.toArray());
        // #39: the LEFT JOIN produces one row per sale_item; group by sale id so
        // buildSaleResponse (which already merges multiple rows into one sale) works.
        Map<Long, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> s : sales) {
            Long saleId = s.get("id") instanceof Number ? ((Number) s.get("id")).longValue() : Long.parseLong(s.get("id").toString());
            grouped.computeIfAbsent(saleId, k -> new ArrayList<>()).add(s);
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (List<Map<String, Object>> rows : grouped.values()) {
            result.add(buildSaleResponse(rows));
        }
        return result;
    }

    // ── get one ──────────────────────────────────────────────────────────

    public Map<String, Object> getById(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.*, si.id AS item_id, si.service_id, si.service_name AS item_service_name, " +
                "si.service_type, si.quantity, si.unit_price, si.total_price, si.duration, si.notes AS item_notes, " +
                "si.appointment_id AS item_appointment_id " +
                "FROM sales s LEFT JOIN sale_items si ON si.sale_id = s.id WHERE s.id = ?", id);
        if (!rows.isEmpty()) {
            Map<String, Object> built = buildSaleResponse(rows);
            List<Long> linked = jdbc.queryForList(
                    "SELECT appointment_id FROM sale_appointments WHERE sale_id = ? ORDER BY appointment_id",
                    Long.class, id);
            if (linked != null && !linked.isEmpty()) {
                built.put("appointmentIds", linked.stream().map(bookingRefs::publicIdOf).toList());
            }
            // UI2-HUBB-029: a partial refund must be visible on the detail, not only in the refund dialog.
            List<Map<String, Object>> refunds = jdbc.queryForList(
                    "SELECT amount, method, reason, created_at FROM sale_refunds WHERE sale_id = ? ORDER BY created_at DESC, id DESC", id);
            java.math.BigDecimal refunded = refunds.stream().map(r -> r.get("amount"))
                    .filter(java.util.Objects::nonNull)
                    .map(a -> new java.math.BigDecimal(a.toString()))
                    .reduce(java.math.BigDecimal.ZERO, java.math.BigDecimal::add);
            Object totalObj = built.get("total");
            java.math.BigDecimal total = totalObj == null ? java.math.BigDecimal.ZERO : new java.math.BigDecimal(totalObj.toString());
            built.put("refundedAmount", refunded);
            built.put("refundStatus", refunded.signum() <= 0 ? "NONE"
                    : refunded.compareTo(total) >= 0 ? "REFUNDED" : "PARTIALLY_REFUNDED");
            built.put("refunds", refunds);
            // UI2-HUBB-036: the tenders (cash, points, gift card...) so the receipt can show them.
            built.put("payments", jdbc.queryForList(
                    "SELECT method, amount, reference FROM sale_payments WHERE sale_id = ? AND amount > 0 ORDER BY id", id));
            return built;
        }

        // #142: not a real sale — a legacy client may be passing an appointment id.
        // This is an explicit fallback, not a swallowed error: a broken sales query
        // above now throws instead of silently masquerading as "not found".
        List<Map<String, Object>> apptRows = jdbc.queryForList(
                "SELECT id, business_id, staff_id, client_id, client_name, client_phone, client_email, " +
                "appointment_date AS sale_date, start_time AS sale_time, price AS total, " +
                "payment_status, status, service_name, notes, created_at " +
                "FROM appointments WHERE id = ?", id);
        if (apptRows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found");
        return buildSaleFromAppointment(apptRows.get(0));
    }

    // ── create ───────────────────────────────────────────────────────────

    @Transactional
    private java.time.ZoneId salonZone(long businessId) {
        try {
            String tz = jdbc.queryForObject("SELECT timezone FROM businesses WHERE id = ?", String.class, businessId);
            return tz == null || tz.isBlank() ? java.time.ZoneOffset.UTC : java.time.ZoneId.of(tz);
        } catch (Exception e) {
            return java.time.ZoneOffset.UTC;
        }
    }

    private com.booksy.payment.api.WalletApi walletApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWalletApi(com.booksy.payment.api.WalletApi walletApi) {
        this.walletApi = walletApi;
    }

    /**
     * A till sale, possibly paid in part or in full from the customer's booqi wallet. The wallet is
     * debited first (code check, balance check, payable to the salon), then the sale is recorded;
     * if recording fails the debit is given back, so money never leaves a wallet without a sale.
     */
    public Map<String, Object> create(SaleRequest req, String idemKey) {
        List<SaleRequest.SalePaymentRequest> wallet = req.payments() == null ? List.of() : req.payments().stream()
                .filter(t -> t.method() != null && "BOOQI_WALLET".equalsIgnoreCase(t.method())).toList();
        if (wallet.isEmpty()) return createInner(req, idemKey);
        var replay = idempotency.lookup("sale", idemKey);
        if (replay.isPresent()) return getById(replay.get());
        if (walletApi == null || !walletApi.isEnabled()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        if (wallet.size() > 1) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "One booqi wallet payment per sale");
        if (req.businessId() == null || req.businessId() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessId is required");
        }
        BigDecimal walletAmount = MoneyUtils.toBigDecimal(wallet.get(0).amount());
        BigDecimal billTotal = (req.items() == null ? List.<SaleItemRequest>of() : req.items()).stream()
                .map(i -> MoneyUtils.toBigDecimal(i.unitPrice()).multiply(BigDecimal.valueOf(Math.max(1, toInt(i.quantity())))))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .subtract(MoneyUtils.toBigDecimal(req.discountAmount())).add(MoneyUtils.toBigDecimal(req.tipAmount()));
        if (walletAmount.signum() <= 0 || walletAmount.compareTo(billTotal.add(new BigDecimal("0.01"))) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Wallet amount must be above 0 and not above the bill");
        }
        var charge = walletApi.chargeByCode(req.businessId(), wallet.get(0).reference(), walletAmount, idemKey);
        Map<String, Object> created;
        try {
            created = createInner(req, idemKey);
        } catch (RuntimeException e) {
            walletApi.reverseCharge(charge.txnId(), "Sale could not be recorded");
            throw e;
        }
        long saleId = ((Number) created.get("id")).longValue();
        walletApi.attachSale(charge.txnId(), saleId);
        // The code was single-use and is spent; keep the wallet transaction on the tender instead.
        jdbc.update("UPDATE sale_payments SET reference = ? WHERE sale_id = ? AND method = 'BOOQI_WALLET'",
                "WALLET:" + charge.txnId(), saleId);
        created.put("walletCustomer", charge.customerName());
        return created;
    }

    private Map<String, Object> createInner(SaleRequest req, String idemKey) {
        // #160: a retry with the same Idempotency-Key returns the already-created sale.
        var replay = idempotency.lookup("sale", idemKey);
        if (replay.isPresent()) return getById(replay.get());

        int businessId = req.businessId() != null ? req.businessId() : 0;
        if (businessId <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "businessId is required");

        LocalDateTime now = LocalDateTime.now();
        // The till's wall clock is the salon's, not the server's (UTC): a sale rung up at 01:00 in
        // Baku belongs to that Baku day, and reports bucket it by this date/hour.
        java.time.ZoneId salonZone = salonZone(businessId);
        String saleDate = req.saleDate() != null ? req.saleDate() : LocalDate.now(salonZone).toString();
        String saleTime = req.saleTime() != null ? req.saleTime()
                : LocalTime.now(salonZone).format(DateTimeFormatter.ofPattern("HH:mm"));

        // Compute totals from items
        List<SaleItemRequest> items = req.items() != null ? req.items() : List.of();
        BigDecimal subtotal = items.stream()
                .map(i -> MoneyUtils.toBigDecimal(i.unitPrice()).multiply(BigDecimal.valueOf(Math.max(1, toInt(i.quantity())))))
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        // Validate that client-supplied subtotal matches computed subtotal
        if (req.subtotal() != null) {
            BigDecimal clientSubtotal = MoneyUtils.toBigDecimal(req.subtotal());
            if (clientSubtotal.subtract(subtotal).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Subtotal " + clientSubtotal + " does not match items sum " + subtotal);
            }
        }
        BigDecimal discountAmount = MoneyUtils.toBigDecimal(req.discountAmount());
        if (discountAmount.compareTo(subtotal.add(new BigDecimal("0.01"))) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Discount amount " + discountAmount + " cannot exceed subtotal " + subtotal);
        }
        BigDecimal tipAmount = MoneyUtils.toBigDecimal(req.tipAmount());
        BigDecimal total = subtotal.subtract(discountAmount).add(tipAmount).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        // Validate split payment amounts
        String paymentMethod = req.paymentMethod() != null ? req.paymentMethod() : "CASH";
        if ("SPLIT".equals(paymentMethod)) {
            BigDecimal splitCash = MoneyUtils.toBigDecimal(req.splitCashAmount());
            BigDecimal splitCard = MoneyUtils.toBigDecimal(req.splitCardAmount());
            if (splitCash.add(splitCard).subtract(total).abs().compareTo(new BigDecimal("0.01")) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Split amounts (" + splitCash + " + " + splitCard + ") must sum to total (" + total + ")");
            }
        }

        // #286: a walk-in (no appointmentId) reports a service happening right now for
        // a specific staff member — if the calendar already has that staff in a
        // different confirmed appointment at this exact moment, that's worth surfacing
        // to the cashier. PM call (2026-09-05): NEVER block the sale over it — a walk-in
        // is real revenue already happening; refusing to record it because the calendar
        // disagrees is worse than a stale calendar. Just flag it in the response.
        // One visit, one ticket: appointmentId and appointmentIds are united, first one is primary.
        java.util.LinkedHashSet<Long> visitIds = new java.util.LinkedHashSet<>();
        Long single = bookingRefs.resolveOrNull(req.appointmentId());
        if (single != null) visitIds.add(single);
        if (req.appointmentIds() != null) {
            for (String ref : req.appointmentIds()) {
                Long id = bookingRefs.resolveOrNull(ref);
                if (id != null) visitIds.add(id);
            }
        }
        if (visitIds.size() > 1) {
            for (Long id : visitIds) {
                List<Map<String, Object>> rows = jdbc.queryForList(
                        "SELECT business_id, payment_status, status FROM appointments WHERE id = ?", id);
                Object owner = rows.isEmpty() ? null : rows.get(0).get("business_id");
                if (!(owner instanceof Number n) || n.intValue() != businessId) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Appointment not found");
                }
                if ("PAID".equals(rows.get(0).get("payment_status"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Appointment " + id + " is already paid");
                }
                if ("CANCELLED".equalsIgnoreCase(String.valueOf(rows.get(0).get("status")))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Appointment " + id + " is cancelled and cannot be on the ticket");
                }
            }
        }
        Long requestedAppointmentId = visitIds.isEmpty() ? null : visitIds.iterator().next();
        Integer conflictingAppointmentId = null;
        Integer walkInStaffId = toIntOrNull(req.staffId());
        if (requestedAppointmentId == null && walkInStaffId != null) {
            try {
                List<Integer> conflicts = jdbc.queryForList(
                        "SELECT id FROM appointments WHERE staff_id = ? AND business_id = ? AND status <> 'CANCELLED' "
                        + "AND appointment_date = ?::date AND start_time <= ?::time AND end_time > ?::time LIMIT 1",
                        Integer.class, walkInStaffId, businessId, saleDate, saleTime, saleTime);
                if (!conflicts.isEmpty()) conflictingAppointmentId = conflicts.get(0);
            } catch (Exception e) {
                // Never let the conflict check itself block a real checkout.
            }
        }

        // #458: give every walk-in (no appointmentId from the client) a lightweight,
        // already-COMPLETED appointment row so `appointments` — the table analytics
        // reads exclusively — stays the single source of truth it expects. Runs in
        // its own REQUIRES_NEW transaction (see WalkInAppointmentLinker's javadoc for
        // why) — catch broadly here: never let this analytics-linkage nicety block a
        // real checkout, whatever goes wrong creating it.
        Long finalAppointmentIdForSale = requestedAppointmentId;
        if (finalAppointmentIdForSale == null) {
            try {
                finalAppointmentIdForSale = appointmentLinker.tryCreateLinkedAppointment(
                        businessId, req, items, saleDate, saleTime, total);
            } catch (Exception e) {
                finalAppointmentIdForSale = null;
            }
        }

        // VAT. Frozen onto the sale at the moment it is rung up: a salon that changes its
        // rate next month must not rewrite what an invoice from today says. A tip is not a
        // taxable supply, so it comes out of the base before the split.
        TaxService.TaxProfile taxProfile = taxService.profileFor(businessId);
        BigDecimal taxable = total.subtract(tipAmount != null ? tipAmount : BigDecimal.ZERO);
        TaxService.TaxSplit taxSplit = TaxService.split(
                taxable, taxProfile.ratePercent(), taxProfile.pricesIncludeTax());

        // Which drawer this sale belongs to, so closing it can total the cash. Null when
        // the salon has not opened one, which is every salon that does not handle cash.
        Long drawerSessionId = jdbc.query(
                "SELECT id FROM cash_drawer_sessions WHERE business_id = ? AND status = 'OPEN' "
                + "ORDER BY opened_at DESC LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, businessId);

        Long saleId = jdbc.queryForObject(
                "INSERT INTO sales (business_id, staff_id, client_id, client_name, client_phone, client_email, " +
                "sale_date, sale_time, subtotal, discount_amount, discount_percent, tip_amount, tip_percent, " +
                "total, payment_method, payment_amount, change_amount, split_cash_amount, split_card_amount, " +
                "status, notes, bill_number, bill_id, appointment_id, tax_amount, tax_rate, drawer_session_id, " +
                "created_at, updated_at) " +
                // sale_date/sale_time are passed as 'yyyy-MM-dd' / 'HH:mm' strings — Postgres
                // won't implicitly bind a varchar param to a date/time column, so cast here.
                "VALUES (?,?,?,?,?,?,?::date,?::time,?,?,?,?,?,?,?,?,?,?,?,'COMPLETED',?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class,
                businessId, toIntOrNull(req.staffId()), toIntOrNull(req.clientId()),
                req.clientName(), req.clientPhone(), req.clientEmail(),
                saleDate, saleTime, subtotal, discountAmount,
                MoneyUtils.toBigDecimal(req.discountPercent()), tipAmount,
                MoneyUtils.toBigDecimal(req.tipPercent()), total,
                paymentMethod,
                MoneyUtils.toBigDecimalOrNull(req.paymentAmount()), MoneyUtils.toBigDecimalOrNull(req.changeAmount()),
                MoneyUtils.toBigDecimalOrNull(req.splitCashAmount()), MoneyUtils.toBigDecimalOrNull(req.splitCardAmount()),
                req.notes(),
                "BILL-" + System.currentTimeMillis(), UUID.randomUUID().toString(),
                finalAppointmentIdForSale,
                taxSplit.tax(), taxSplit.ratePercent(), drawerSessionId,
                Timestamp.valueOf(now), Timestamp.valueOf(now));

        if (saleId == null) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to create sale");
        idempotency.record("sale", idemKey, saleId);   // #160

        // The tenders. A bill settled half on a card and half in notes is one sale with two
        // rows here — which is also what lets the cash drawer count only the notes.
        List<SaleRequest.SalePaymentRequest> tenders = req.payments() != null ? req.payments() : List.of();
        if (!tenders.isEmpty()) {
            List<Object[]> tenderRows = new ArrayList<>(tenders.size());
            for (SaleRequest.SalePaymentRequest tender : tenders) {
                BigDecimal amount = MoneyUtils.toBigDecimal(tender.amount());
                if (amount.signum() <= 0) {
                    continue;
                }
                tenderRows.add(new Object[]{
                        saleId,
                        tender.method() != null ? tender.method().toUpperCase() : "CASH",
                        amount,
                        tender.reference()});
            }
            if (!tenderRows.isEmpty()) {
                jdbc.batchUpdate(
                        "INSERT INTO sale_payments (sale_id, method, amount, reference) VALUES (?,?,?,?)",
                        tenderRows);
            }
        } else if (MoneyUtils.toBigDecimal(req.splitCashAmount()).signum() > 0
                || MoneyUtils.toBigDecimal(req.splitCardAmount()).signum() > 0) {
            // The old two-column split, written into the same table so everything
            // downstream reads one shape rather than two.
            List<Object[]> legacy = new ArrayList<>(2);
            BigDecimal cash = MoneyUtils.toBigDecimal(req.splitCashAmount());
            BigDecimal card = MoneyUtils.toBigDecimal(req.splitCardAmount());
            if (cash.signum() > 0) legacy.add(new Object[]{saleId, "CASH", cash, null});
            if (card.signum() > 0) legacy.add(new Object[]{saleId, "CARD_TERMINAL", card, null});
            jdbc.batchUpdate("INSERT INTO sale_payments (sale_id, method, amount, reference) VALUES (?,?,?,?)", legacy);
        }

        // The tip, and who it belongs to. A tip recorded only on the sale is revenue for
        // the salon; the person who earned it needs their own row, and a cash tip is
        // already in their hand so it is marked settled on the spot.
        List<SaleRequest.SaleTipRequest> tipLines = req.tips() != null ? req.tips() : List.of();
        if (!tipLines.isEmpty()) {
            for (SaleRequest.SaleTipRequest tip : tipLines) {
                BigDecimal amount = MoneyUtils.toBigDecimal(tip.amount());
                if (amount.signum() <= 0) {
                    continue;
                }
                String method = tip.method() != null ? tip.method().toUpperCase() : "CARD";
                boolean cashTip = "CASH".equals(method);
                jdbc.update(
                        "INSERT INTO sale_tips (business_id, sale_id, staff_id, amount, method, paid_out, paid_out_at) "
                        + "VALUES (?,?,?,?,?,?, CASE WHEN ? THEN NOW() ELSE NULL END)",
                        businessId, saleId,
                        tip.staffId() != null ? tip.staffId() : (req.staffId() == null ? null : req.staffId().longValue()),
                        amount, method, cashTip, cashTip);
            }
        } else if (tipAmount != null && tipAmount.signum() > 0 && req.staffId() != null) {
            // No breakdown given: the whole tip goes to whoever did the work, which is
            // what a single-chair salon means when it types a tip in.
            boolean cashTip = "CASH".equalsIgnoreCase(paymentMethod);
            jdbc.update(
                    "INSERT INTO sale_tips (business_id, sale_id, staff_id, amount, method, paid_out, paid_out_at) "
                    + "VALUES (?,?,?,?,?,?, CASE WHEN ? THEN NOW() ELSE NULL END)",
                    businessId, saleId, req.staffId().longValue(), tipAmount,
                    cashTip ? "CASH" : "CARD", cashTip, cashTip);
        }

        // Insert items — #144: one batchUpdate instead of a jdbc.update per row.
        if (!items.isEmpty()) {
            List<Object[]> itemRows = new ArrayList<>(items.size());
            for (SaleItemRequest item : items) {
                BigDecimal unitPrice = MoneyUtils.toBigDecimal(item.unitPrice());
                int qty = Math.max(1, toInt(item.quantity()));
                BigDecimal totalPrice = unitPrice.multiply(BigDecimal.valueOf(qty)).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
                // Per line, because a salon selling treatments at one rate and retail at
                // another has to show both on the same invoice.
                BigDecimal lineRate = taxService.rateForService(taxProfile, item.serviceId() == null
                        ? null : item.serviceId().longValue());   // a product line has no service id: default rate
                TaxService.TaxSplit lineTax = TaxService.split(
                        totalPrice, lineRate, taxProfile.pricesIncludeTax());
                itemRows.add(new Object[]{
                        saleId, toIntOrNull(item.catalogId()),
                        item.serviceName(), item.serviceType() != null ? item.serviceType() : "SERVICE",
                        qty, unitPrice, totalPrice,
                        item.duration(), item.notes(),
                        lineRate, lineTax.tax()});
            }
            jdbc.batchUpdate(
                    "INSERT INTO sale_items (sale_id, service_id, service_name, service_type, quantity, unit_price, total_price, duration, notes, tax_rate, tax_amount) " +
                    "VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    itemRows);

            // #290: a PRODUCT-type line item's `serviceId` is a product id (sale_items
            // has no real FK to `services` — this loose column already carries the sold
            // catalog item's id regardless of type, same as every existing SERVICE row).
            // Decrement real stock through the published module boundary; a failure here
            // must never fail the checkout itself (see ProductApiImpl).
            for (SaleItemRequest item : items) {
                if ("PRODUCT".equalsIgnoreCase(item.serviceType()) && item.catalogId() != null) {
                    productApi.decrementStock(item.catalogId(), Math.max(1, toInt(item.quantity())));
                }
            }

            // The other half: a bottle sold over the counter came off stock, and the 60ml
            // of tube stock a colour gets through came off nothing — which is most of what
            // a salon actually consumes, so the figure drifted away from the shelf.
            productApi.consumeForSale(businessId, saleId);
        }

        // #29: only the POS-confirm and Stripe-webhook paths recorded commissions, so a
        // sale created through POST /api/sales paid the staff member nothing — the same
        // work, commissioned or not depending on which screen rang it up. The pro-rata
        // split is shared with PaymentConfirmationService so the two cannot drift (#34):
        // the base is subtotal - discount, never the total, because the total carries the
        // tip and a tip is not commissionable.
        BigDecimal netSale = subtotal.subtract(discountAmount).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        Long commissionStaffId = req.staffId() == null ? null : req.staffId().longValue();
        List<SaleCommissionLines.Gross> grossLines = new ArrayList<>();
        for (SaleItemRequest item : items) {
            int q = Math.max(1, toInt(item.quantity()));
            grossLines.add(new SaleCommissionLines.Gross(commissionStaffId,
                    item.serviceId() == null ? null : item.serviceId().longValue(),
                    item.serviceType(),
                    MoneyUtils.toBigDecimal(item.unitPrice()).multiply(BigDecimal.valueOf(q))));
        }
        try {
            commissionApi.recordSaleCommissions(businessId, saleId, finalAppointmentIdForSale,
                    SaleCommissionLines.prorate(grossLines, subtotal, netSale));
        } catch (Exception e) {
            // Never fail a recorded sale because the commission write did not land.
            log.warn("Commission recording failed for sale {}: {}", saleId, e.toString());
        }

        // Sync payment status back to every appointment on the ticket
        List<Long> settled = new ArrayList<>(visitIds);
        if (settled.isEmpty() && finalAppointmentIdForSale != null) settled.add(finalAppointmentIdForSale);
        for (Long apptId : settled) {
            try {
                // qa-fix: a paid visit IS a finished visit. Nothing ever moved a booked appointment to
                // COMPLETED, so reviews ("only a completed appointment can be reviewed") and the review
                // prompt could never fire for a real booking. The state machine allows
                // PENDING/CONFIRMED -> COMPLETED; cancelled / no-show rows are left alone.
                jdbc.update("UPDATE appointments SET payment_status = 'PAID', "
                    + "status = CASE WHEN status IN ('PENDING','CONFIRMED') THEN 'COMPLETED' ELSE status END, "
                    + "updated_at = NOW() WHERE id = ?", apptId);
            } catch (Exception ignored) { /* Non-fatal — appointment may not exist or be linked */ }
        }
        // A FROM / RANGE booking was priced at its minimum; the line the till sold it for is its
        // price now (only the visits the till named, never the auto-created walk-in row).
        List<VariablePriceSettlement.Line> soldLines = new ArrayList<>();
        for (SaleItemRequest item : items) {
            soldLines.add(new VariablePriceSettlement.Line(null,
                    item.serviceId() == null ? null : item.serviceId().longValue(), item.serviceType(),
                    MoneyUtils.toBigDecimal(item.unitPrice()).multiply(BigDecimal.valueOf(Math.max(1, toInt(item.quantity()))))));
        }
        VariablePriceSettlement.syncFinalPrices(jdbc, businessId, visitIds, soldLines);
        if (visitIds.size() > 1) {
            for (Long apptId : visitIds) {
                jdbc.update("INSERT INTO sale_appointments (sale_id, appointment_id) VALUES (?,?) "
                        + "ON CONFLICT DO NOTHING", saleId, apptId);
            }
        }

        Map<String, Object> response = getById(saleId);
        response.put("staffConflict", conflictingAppointmentId != null);   // #286
        response.put("conflictingAppointmentId", conflictingAppointmentId == null ? null : bookingRefs.publicIdOf(conflictingAppointmentId));
        return response;
    }

    // ── cancel ───────────────────────────────────────────────────────────

    @Transactional
    public void cancel(long id) {
        Timestamp now = Timestamp.valueOf(LocalDateTime.now());
        // #142: no swallow-and-retry. Cancel the sale row; only if there is none, try
        // the same id as a legacy appointment-as-sale. A DB error propagates.
        Long linkedAppointment = jdbc.query(
                "SELECT appointment_id FROM sales WHERE id = ?",
                rs -> rs.next() ? (Long) rs.getObject(1, Long.class) : null, id);
        // A visit ticket settled several appointments; voiding it reverts every one of them.
        List<Long> visitAppointments = jdbc.queryForList(
                "SELECT appointment_id FROM sale_appointments WHERE sale_id = ? ORDER BY appointment_id",
                Long.class, id);
        int salesRows = jdbc.update("UPDATE sales SET status = 'CANCELLED', updated_at = ? WHERE id = ?", now, id);

        if (salesRows > 0) {
            // A voided sale paid from a booqi wallet gives the customer's money back to the wallet.
            if (walletApi != null) {
                java.math.BigDecimal back = walletApi.refundableOnSale(id);
                if (back.signum() > 0) walletApi.refundSale(id, back, "cancel:" + id);
            }
            // #242: a cancelled sale must reconcile the money — refund a linked paid
            // booking and cancel its commissions.
            java.util.LinkedHashSet<Long> toRevert = new java.util.LinkedHashSet<>();
            if (linkedAppointment != null) toRevert.add(linkedAppointment);
            if (visitAppointments != null) toRevert.addAll(visitAppointments);
            if (toRevert.isEmpty()) {
                refundService.reconcileCancelledSale(null, id, "Sale " + id + " cancelled");
            }
            for (Long apptId : toRevert) {
                refundService.reconcileCancelledSale(apptId, id, "Sale " + id + " cancelled");
            }
            return;
        }
        // legacy appointment-as-sale path
        if (jdbc.update("UPDATE appointments SET status = 'CANCELLED', updated_at = ? WHERE id = ?", now, id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found");
        }
        refundService.reconcileCancelledSale(id, "Sale " + id + " cancelled");
    }

    // ── response builders ────────────────────────────────────────────────

    private java.util.UUID publicIdOfAppointment(Object appointmentId) {
        return appointmentId instanceof Number n ? bookingRefs.publicIdOf(n.longValue()) : null;
    }

    private Map<String, Object> buildSaleResponse(List<Map<String, Object>> rows) {
        Map<String, Object> row = rows.get(0);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", row.get("id"));
        r.put("businessId", row.get("business_id"));
        r.put("staffId", row.get("staff_id"));
        r.put("staffName", resolveStaffName(row));
        // The column is written on both sale paths (#38) and was never read back, so every
        // sale reported appointmentId null and receipts could not point at the visit.
        r.put("appointmentId", publicIdOfAppointment(row.get("appointment_id")));
        r.put("clientId", row.get("client_id"));
        r.put("clientName", row.get("client_name"));
        r.put("clientPhone", row.get("client_phone"));
        r.put("clientEmail", row.get("client_email"));

        Object saleDate = row.get("sale_date");
        Object saleTime = row.get("sale_time");
        r.put("saleDate", saleDate != null ? saleDate.toString() : "");
        r.put("saleTime", saleTime != null ? saleTime.toString() : "");

        r.put("subtotal", row.getOrDefault("subtotal", row.getOrDefault("total", BigDecimal.ZERO)));
        r.put("discountAmount", row.getOrDefault("discount_amount", BigDecimal.ZERO));
        r.put("discountPercent", row.getOrDefault("discount_percent", BigDecimal.ZERO));
        r.put("tipAmount", row.getOrDefault("tip_amount", BigDecimal.ZERO));
        r.put("tipPercent", row.getOrDefault("tip_percent", BigDecimal.ZERO));
        r.put("total", row.getOrDefault("total", BigDecimal.ZERO));
        r.put("paymentMethod", row.getOrDefault("payment_method", "CASH"));
        r.put("paymentAmount", row.getOrDefault("payment_amount", row.getOrDefault("total", BigDecimal.ZERO)));
        r.put("changeAmount", row.getOrDefault("change_amount", BigDecimal.ZERO));
        r.put("splitCashAmount", row.get("split_cash_amount"));
        r.put("splitCardAmount", row.get("split_card_amount"));
        r.put("status", row.getOrDefault("status", "COMPLETED"));
        r.put("notes", row.get("notes"));
        r.put("billNumber", row.get("bill_number"));
        r.put("billId", row.get("bill_id"));

        // Collect items from ALL rows (one row per sale_item due to LEFT JOIN)
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> r2 : rows) {
            if (r2.containsKey("item_id") && r2.get("item_id") != null) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", r2.get("item_id"));
                item.put("serviceId", r2.get("service_id"));
                item.put("serviceName", r2.getOrDefault("item_service_name", r2.get("service_name")));
                item.put("serviceType", r2.getOrDefault("service_type", "SERVICE"));
                item.put("quantity", r2.getOrDefault("quantity", 1));
                item.put("unitPrice", r2.getOrDefault("unit_price", r2.getOrDefault("total", BigDecimal.ZERO)));
                item.put("totalPrice", r2.getOrDefault("total_price", r2.getOrDefault("total", BigDecimal.ZERO)));
                item.put("duration", r2.get("duration"));
                item.put("appointmentId", publicIdOfAppointment(r2.get("item_appointment_id")));
                items.add(item);
            }
        }
        r.put("items", items);
        return r;
    }

    private Map<String, Object> buildSaleFromAppointment(Map<String, Object> row) {
        Map<String, Object> r = new LinkedHashMap<>();
        // UUID phase 2: this pseudo-sale is an appointment — its id is the appointment's public
        // id (a string, so the SALE id flip leaves it alone), never the number.
        java.util.UUID apptPublicId = publicIdOfAppointment(row.get("id"));
        String apptRef = apptPublicId == null ? null : apptPublicId.toString();
        r.put("id", apptRef);
        r.put("businessId", row.get("business_id"));
        r.put("staffId", row.get("staff_id"));
        r.put("staffName", resolveStaffName(row));
        // The column is written on both sale paths (#38) and was never read back, so every
        // sale reported appointmentId null and receipts could not point at the visit.
        r.put("appointmentId", publicIdOfAppointment(row.get("appointment_id")));
        r.put("clientId", row.get("client_id"));
        r.put("clientName", row.get("client_name"));
        r.put("clientPhone", row.get("client_phone"));
        r.put("clientEmail", row.get("client_email"));

        Object saleDate = row.get("sale_date");
        Object saleTime = row.get("sale_time");
        r.put("saleDate", saleDate != null ? saleDate.toString() : "");
        r.put("saleTime", saleTime != null ? saleTime.toString() : "");

        BigDecimal total = row.get("total") instanceof BigDecimal ? (BigDecimal) row.get("total") : BigDecimal.ZERO;
        r.put("subtotal", total);
        r.put("discountAmount", BigDecimal.ZERO);
        r.put("discountPercent", BigDecimal.ZERO);
        r.put("tipAmount", BigDecimal.ZERO);
        r.put("tipPercent", BigDecimal.ZERO);
        r.put("total", total);
        r.put("paymentMethod", "CASH");
        r.put("paymentAmount", total);
        r.put("changeAmount", BigDecimal.ZERO);
        r.put("splitCashAmount", null);
        r.put("splitCardAmount", null);
        r.put("status", "COMPLETED");
        r.put("notes", row.get("notes"));
        r.put("billNumber", apptRef == null ? "APT" : "APT-" + apptRef.substring(0, 8).toUpperCase());
        r.put("billId", apptRef);

        // Single service item from appointment
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", apptRef);
        item.put("serviceId", null);
        item.put("serviceName", row.getOrDefault("service_name", "Service"));
        item.put("serviceType", "SERVICE");
        item.put("quantity", 1);
        item.put("unitPrice", total);
        item.put("totalPrice", total);
        item.put("duration", null);
        r.put("items", List.of(item));
        return r;
    }

    // ── #458: walk-in Quick Sale → linked appointment ───────────────────────

    /**
     * Creates a lightweight, already-COMPLETED/PAID {@code appointments} row for a
     * walk-in sale with no {@code appointmentId}, so analytics (which reads
     * {@code appointments} exclusively) sees this revenue. Never blocks the sale
     * itself: the {@code no_overlap_booking} exclusion constraint could plausibly
     * reject this if the same staff member is "double-booked" at the exact same
     * second by a second concurrent walk-in — on ANY failure here we fall back to
     * the pre-#458 behavior (appointment_id stays NULL) rather than 500ing a real
     * checkout over an analytics-linkage nicety.
     */
    private Long tryCreateLinkedAppointment(int businessId, SaleRequest req, List<SaleItemRequest> items,
            String saleDate, String saleTime, BigDecimal total) {
        try {
            SaleItemRequest first = items.isEmpty() ? null : items.get(0);
            int durationMinutes = items.stream().mapToInt(i -> parseDurationMinutes(i.duration())).sum();
            if (durationMinutes <= 0) durationMinutes = 30;   // no known duration — a sensible walk-in default

            LocalTime start = LocalTime.parse(saleTime);
            LocalTime end = start.plusMinutes(durationMinutes);
            if (!end.isAfter(start)) end = LocalTime.of(23, 59);   // wrapped past midnight — clamp, don't violate chk_time_order

            return jdbc.queryForObject(
                    "INSERT INTO appointments (business_id, staff_id, client_id, service_id, appointment_date, " +
                    "start_time, end_time, status, payment_status, service_name, client_name, client_phone, " +
                    "client_email, price, notes, created_at, updated_at, booking_source) " +
                    "VALUES (?,?,?,?,?::date,?,?,'COMPLETED','PAID',?,?,?,?,?,?,NOW(),NOW(),'hub') RETURNING id",
                    Long.class,
                    businessId, toIntOrNull(req.staffId()), toIntOrNull(req.clientId()),
                    first != null ? toIntOrNull(first.serviceId()) : null,
                    saleDate, java.sql.Time.valueOf(start), java.sql.Time.valueOf(end),
                    first != null ? first.serviceName() : "Walk-in sale",
                    req.clientName(), req.clientPhone(), req.clientEmail(),
                    total, "Auto-created for walk-in Quick Sale (#458)");
        } catch (Exception e) {
            return null;
        }
    }

    private int parseDurationMinutes(String duration) {
        if (duration == null) return 0;
        try { return Integer.parseInt(duration.replaceAll("[^0-9]", "")); } catch (NumberFormatException e) { return 0; }
    }

    // ── primitives ───────────────────────────────────────────────────────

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

    /** Look up the staff member's display name for a sale row, if a staff_id is present. */
    private String resolveStaffName(Map<String, Object> row) {
        Object sid = row.get("staff_id");
        if (sid == null) return null;
        long id = sid instanceof Number ? ((Number) sid).longValue() : Long.parseLong(sid.toString());
        return staffDirectory.findStaff(id)
                .map(StaffInfo::name)
                .orElse(null);
    }
}

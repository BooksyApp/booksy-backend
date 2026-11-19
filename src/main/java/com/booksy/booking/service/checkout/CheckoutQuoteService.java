package com.booksy.booking.service.checkout;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * The till's bill, priced by the system rather than by the cashier.
 *
 * <p>The checkout used to ask the cashier to notice a package, pick a membership, type a
 * wallet amount and remember a deposit. Everything the salon already knows is applied
 * here, in a fixed order, and returned line by line so each benefit can be seen and
 * removed:
 *
 * <ol>
 *   <li>a membership session or package session covering a service (that line becomes 0);
 *   <li>the promo the booking was made with (a manual discount when there is none);
 *   <li>a deposit already taken, points spent at booking, an online prepayment;
 *   <li>the client's old debt — reported, added only when asked;
 *   <li>a gift card, only when its code is entered;
 *   <li>wallet credit, up to what is due;
 *   <li>loyalty points — never spent unless asked; offered as a suggestion.
 * </ol>
 *
 * <p>Nothing is written. {@code POST /api/payment-confirmation} re-checks every part of it
 * (sessions, wallet, card, totals) when the sale is made, and refuses a bill that changed
 * since it was quoted ({@code quoteBillDue}).
 */
@Service
public class CheckoutQuoteService {

    private static final BigDecimal CENT = new BigDecimal("0.01");

    private final CheckoutQuoteData data;

    public CheckoutQuoteService(CheckoutQuoteData data) {
        this.data = data;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> quote(int businessId, Map<String, Object> body) {
        Long clientId = toLong(body.get("clientId"));
        if (clientId != null && !data.clientBelongsTo(businessId, clientId)) {
            // Another salon's client: their packages, wallet and debt are not this salon's to see.
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        }
        List<Long> apptIds = new ArrayList<>();
        if (body.get("appointmentIds") instanceof List<?> ids) {
            for (Object o : ids) {
                Long id = toLong(o);
                if (id != null) apptIds.add(id);
            }
        }
        for (Long id : apptIds) {
            if (!data.appointmentBelongsTo(businessId, id)) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Appointment not found");
            }
        }
        Set<String> removed = new HashSet<>();
        if (body.get("removed") instanceof List<?> r) r.forEach(o -> removed.add(String.valueOf(o)));
        boolean usePoints = "true".equals(String.valueOf(body.get("usePoints")));
        boolean includeDebt = "true".equals(String.valueOf(body.get("includeDebt")));

        List<Map<String, Object>> items = body.get("items") instanceof List<?> l
                ? (List<Map<String, Object>>) l : List.of();

        // ── lines and (a) membership / package sessions ──
        List<CheckoutQuoteData.HeldMembership> memberships = clientId == null ? List.of()
                : new ArrayList<>(data.memberships(businessId, clientId));
        List<CheckoutQuoteData.HeldPackage> packages = clientId == null ? List.of()
                : data.packages(businessId, clientId).stream()
                        .filter(p -> p.expiresAt() == null || p.expiresAt().isAfter(data.now()))
                        .filter(p -> p.sessionsLeft() > 0)
                        .sorted((a, b) -> a.purchasedAt() == null || b.purchasedAt() == null ? 0
                                : a.purchasedAt().compareTo(b.purchasedAt()))
                        .toList();
        Map<Long, Integer> memLeft = new HashMap<>();
        memberships.forEach(m -> memLeft.put(m.id(), m.sessionsLeft()));
        Map<Long, Integer> pkgLeft = new HashMap<>();
        packages.forEach(p -> pkgLeft.put(p.id(), p.sessionsLeft()));

        BigDecimal subtotal = BigDecimal.ZERO;
        BigDecimal covered = BigDecimal.ZERO;
        List<Map<String, Object>> lines = new ArrayList<>();
        Map<String, String> coverage = new LinkedHashMap<>();
        for (int i = 0; i < items.size(); i++) {
            Map<String, Object> item = items.get(i);
            String lineId = item.get("lineId") == null ? String.valueOf(i) : String.valueOf(item.get("lineId"));
            int qty = Math.max(1, toInt(item.get("quantity")));
            BigDecimal unit = money(data.unitPrice(businessId, item));
            BigDecimal amount = money(unit.multiply(BigDecimal.valueOf(qty)));
            subtotal = subtotal.add(amount);
            Long serviceId = toLong(item.get("serviceId"));

            List<Map<String, Object>> benefits = new ArrayList<>();
            // Only a service line, one session per line (the sale consumes one per line).
            if (clientId != null && serviceId != null && item.get("productId") == null) {
                String memId = "MEMBERSHIP:" + lineId;
                String pkgId = "PACKAGE:" + lineId;
                CheckoutQuoteData.HeldMembership mem = removed.contains(memId) ? null
                        : memberships.stream()
                                .filter(m -> memLeft.get(m.id()) > 0)
                                .filter(m -> m.serviceIds().isEmpty() || m.serviceIds().contains(serviceId))
                                .findFirst().orElse(null);
                if (mem != null) {
                    memLeft.put(mem.id(), memLeft.get(mem.id()) - 1);
                    benefits.add(benefit(memId, "MEMBERSHIP", mem.name(), memLeft.get(mem.id()), mem.sessionsTotal(), amount));
                    coverage.put(lineId, "MEMBERSHIP");
                    covered = covered.add(amount);
                } else if (!removed.contains(pkgId)) {
                    CheckoutQuoteData.HeldPackage pkg = packages.stream()
                            .filter(p -> pkgLeft.get(p.id()) > 0)
                            .filter(p -> p.serviceId() == null || p.serviceId().equals(serviceId))
                            .findFirst().orElse(null);
                    if (pkg != null) {
                        pkgLeft.put(pkg.id(), pkgLeft.get(pkg.id()) - 1);
                        benefits.add(benefit(pkgId, "PACKAGE", pkg.name(), pkgLeft.get(pkg.id()), pkg.sessionsTotal(), amount));
                        coverage.put(lineId, "PACKAGE");
                        covered = covered.add(amount);
                    }
                }
            }
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("lineId", lineId);
            line.put("name", item.get("name"));
            line.put("staffName", item.get("staffName"));
            line.put("quantity", qty);
            line.put("unitPrice", unit);
            line.put("amount", amount);
            line.put("benefits", benefits);
            lines.add(line);
        }
        subtotal = money(subtotal);

        // ── (b) the booking's promo, else a manual discount ──
        List<Map<String, Object>> credits = new ArrayList<>();
        CheckoutQuoteData.BookedPromo promo = data.bookedPromo(businessId, apptIds);
        BigDecimal discount;
        String promoCode = null;
        if (promo != null && promo.code() != null && !promo.code().isBlank()) {
            discount = money(data.promoDiscount(businessId, promo, subtotal));
            promoCode = promo.code();
            if (discount.signum() > 0) credits.add(credit("PROMO", "PROMO", discount, promoCode));
        } else {
            discount = money(nonNegative(toMoney(body.get("discountAmount"))));
            if (discount.signum() > 0) credits.add(credit("DISCOUNT", "DISCOUNT", discount, null));
        }
        if (discount.compareTo(subtotal) > 0) discount = subtotal;
        BigDecimal tip = money(nonNegative(toMoney(body.get("tipAmount"))));

        // ── (c) already paid ──
        BigDecimal deposit = money(nonNegative(data.depositPaid(businessId, apptIds)));
        BigDecimal billBeforeDeposit = subtotal.subtract(discount).add(tip).subtract(covered).max(BigDecimal.ZERO);
        deposit = deposit.min(billBeforeDeposit);
        if (deposit.signum() > 0) credits.add(credit("DEPOSIT", "DEPOSIT", deposit, null));
        BigDecimal bookedPoints = money(nonNegative(data.bookedPointsValue(businessId, apptIds)))
                .min(billBeforeDeposit.subtract(deposit));
        if (bookedPoints.signum() > 0) credits.add(credit("BOOKED_POINTS", "BOOKED_POINTS", bookedPoints, null));
        // What the sale asks for before any tender; the confirm endpoint computes the same.
        BigDecimal billDue = money(billBeforeDeposit.subtract(deposit).subtract(bookedPoints).max(BigDecimal.ZERO));

        List<Map<String, Object>> tenders = new ArrayList<>();
        List<Map<String, Object>> payments = new ArrayList<>();
        BigDecimal left = billDue;
        BigDecimal prepaid = money(nonNegative(data.prepaidOnline(businessId, apptIds))).min(left);
        if (prepaid.signum() > 0) {
            tenders.add(tender("PREPAID", "PREPAID", prepaid, false));
            payments.add(payment("PREPAID", prepaid));
            left = left.subtract(prepaid);
        }

        // ── (d) old debt: reported, added only on request ──
        Map<String, Object> debt = null;
        if (clientId != null) {
            BigDecimal owed = money(nonNegative(data.debt(clientId)));
            if (owed.signum() > 0) {
                debt = new LinkedHashMap<>();
                debt.put("amount", owed);
                debt.put("included", includeDebt);
            }
        }

        // ── gift card, by code only ──
        String code = body.get("giftCardCode") == null ? "" : String.valueOf(body.get("giftCardCode")).trim().toUpperCase();
        if (!code.isEmpty() && !removed.contains("GIFT_CARD") && left.signum() > 0) {
            BigDecimal take = money(nonNegative(data.giftCardBalance(businessId, code))).min(left);
            if (take.signum() > 0) {
                Map<String, Object> t = tender("GIFT_CARD", "GIFT_CARD", take, true);
                t.put("giftCardCode", code);
                tenders.add(t);
                Map<String, Object> p = payment("GIFT_CARD", take);
                p.put("giftCardCode", code);
                payments.add(p);
                left = left.subtract(take);
            }
        }

        // ── (e) wallet credit, up to what is due ──
        if (clientId != null && !removed.contains("WALLET") && left.signum() > 0) {
            BigDecimal take = money(nonNegative(data.walletCredit(clientId))).min(left);
            if (take.signum() > 0) {
                tenders.add(tender("WALLET", "WALLET", take, true));
                payments.add(payment("WALLET", take));
                left = left.subtract(take);
            }
        }

        // ── (f) points: a suggestion, spent only when asked ──
        Map<String, Object> pointsSuggestion = null;
        if (clientId != null && left.signum() > 0) {
            long balance = data.pointsBalance(businessId, clientId);
            BigDecimal worth = balance > 0 ? money(nonNegative(data.pointsWorth(balance))) : BigDecimal.ZERO;
            if (worth.signum() > 0) {
                BigDecimal value = worth.min(left);
                // Never more points than the value needs (100 points = 1, as LoyaltyService).
                long points = value.compareTo(worth) == 0 ? balance
                        : value.movePointRight(2).setScale(0, RoundingMode.CEILING).longValue();
                points = Math.min(points, balance);
                pointsSuggestion = new LinkedHashMap<>();
                pointsSuggestion.put("points", points);
                pointsSuggestion.put("amount", value);
                pointsSuggestion.put("applied", usePoints);
                if (usePoints) {
                    Map<String, Object> t = tender("POINTS", "POINTS", value, true);
                    t.put("points", points);
                    tenders.add(t);
                    Map<String, Object> p = payment("POINTS", value);
                    p.put("points", points);
                    payments.add(p);
                    left = left.subtract(value);
                }
            }
        }

        BigDecimal due = money(left.max(BigDecimal.ZERO));
        BigDecimal debtAdded = debt != null && includeDebt ? (BigDecimal) debt.get("amount") : BigDecimal.ZERO;

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("lines", lines);
        out.put("subtotal", subtotal);
        out.put("discount", discount);
        out.put("tip", tip);
        out.put("promoCode", promoCode);
        out.put("credits", credits);
        out.put("tenders", tenders);
        out.put("pointsSuggestion", pointsSuggestion);
        out.put("debt", debt);
        out.put("billDue", billDue);
        // To take now by cash or card: the bill after every tender, plus old debt when included.
        out.put("due", money(due.add(debtAdded)));
        out.put("saleDue", due);
        out.put("coverage", coverage);
        out.put("payments", payments);
        return out;
    }

    private static Map<String, Object> benefit(String id, String kind, String name, int left, int total, BigDecimal amount) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        b.put("kind", kind);
        b.put("name", name);
        b.put("sessionsLeft", left);
        b.put("sessionsTotal", total);
        b.put("amount", amount);
        b.put("removable", true);
        return b;
    }

    private static Map<String, Object> credit(String id, String kind, BigDecimal amount, String code) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("id", id);
        c.put("kind", kind);
        c.put("amount", amount);
        c.put("removable", false);
        if (code != null) c.put("code", code);
        return c;
    }

    private static Map<String, Object> tender(String id, String kind, BigDecimal amount, boolean removable) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("id", id);
        t.put("kind", kind);
        t.put("amount", amount);
        t.put("removable", removable);
        return t;
    }

    private static Map<String, Object> payment(String method, BigDecimal amount) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("method", method);
        p.put("amount", amount);
        return p;
    }

    private static BigDecimal money(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nonNegative(BigDecimal v) {
        return v == null || v.signum() < 0 ? BigDecimal.ZERO : v;
    }

    private static BigDecimal toMoney(Object v) {
        if (v == null) return BigDecimal.ZERO;
        try {
            return new BigDecimal(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private static int toInt(Object v) {
        if (v instanceof Number n) return n.intValue();
        try {
            return v == null ? 0 : Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Long toLong(Object v) {
        if (v instanceof Number n) return n.longValue();
        if (v == null) return null;
        try {
            String s = String.valueOf(v).trim();
            return s.isEmpty() ? null : Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}

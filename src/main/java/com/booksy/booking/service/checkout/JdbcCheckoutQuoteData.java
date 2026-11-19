package com.booksy.booking.service.checkout;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.ClientBalanceService;
import com.booksy.booking.service.PaymentConfirmationService;
import com.booksy.growth.api.LoyaltyApi;
import com.booksy.growth.api.PromoApi;
import com.booksy.growth.api.StoredValueApi;

/** The quote's reads, every one scoped to the salon asking. Nothing here writes. */
@Component
public class JdbcCheckoutQuoteData implements CheckoutQuoteData {

    private final JdbcTemplate jdbc;
    private final PaymentConfirmationService sales;
    private final PromoApi promoApi;
    private final StoredValueApi storedValue;
    private final LoyaltyApi loyaltyApi;
    private final ClientBalanceService balances;

    public JdbcCheckoutQuoteData(JdbcTemplate jdbc, PaymentConfirmationService sales, PromoApi promoApi,
            StoredValueApi storedValue, LoyaltyApi loyaltyApi, ClientBalanceService balances) {
        this.jdbc = jdbc;
        this.sales = sales;
        this.promoApi = promoApi;
        this.storedValue = storedValue;
        this.loyaltyApi = loyaltyApi;
        this.balances = balances;
    }

    @Override
    public boolean clientBelongsTo(int businessId, long clientId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM clients WHERE id = ? AND business_id = ?",
                Integer.class, clientId, businessId);
        return n != null && n > 0;
    }

    @Override
    public boolean appointmentBelongsTo(int businessId, long appointmentId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM appointments WHERE id = ? AND business_id = ?",
                Integer.class, appointmentId, businessId);
        return n != null && n > 0;
    }

    @Override
    public BigDecimal unitPrice(int businessId, Map<String, Object> item) {
        return sales.unitPriceFor(businessId, item);
    }

    @Override
    public List<HeldPackage> packages(int businessId, long clientId) {
        return jdbc.query(
                "SELECT cp.id, sp.name, sp.service_id, cp.sessions_remaining, sp.sessions_total, cp.expires_at, "
                + "cp.purchased_at FROM client_packages cp JOIN service_packages sp ON sp.id = cp.package_id "
                + "WHERE cp.client_id = ? AND sp.business_id = ? AND cp.sessions_remaining > 0",
                (rs, i) -> new HeldPackage(rs.getLong(1), rs.getString(2),
                        rs.getObject(3) == null ? null : rs.getLong(3), rs.getInt(4), rs.getInt(5),
                        instant(rs.getTimestamp(6)), instant(rs.getTimestamp(7))),
                clientId, businessId);
    }

    @Override
    public List<HeldMembership> memberships(int businessId, long clientId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT cm.id, m.id AS membership_id, m.name, cm.sessions_remaining, m.included_sessions "
                + "FROM client_memberships cm JOIN memberships m ON m.id = cm.membership_id "
                + "WHERE cm.client_id = ? AND m.business_id = ? AND cm.status <> 'EXPIRED' "
                + "AND cm.renews_at > now() AND cm.sessions_remaining > 0 ORDER BY cm.started_at ASC",
                clientId, businessId);
        List<HeldMembership> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            List<Long> services = jdbc.queryForList(
                    "SELECT service_id FROM membership_services WHERE membership_id = ?", Long.class,
                    ((Number) r.get("membership_id")).longValue());
            out.add(new HeldMembership(((Number) r.get("id")).longValue(), String.valueOf(r.get("name")), services,
                    ((Number) r.get("sessions_remaining")).intValue(), ((Number) r.get("included_sessions")).intValue()));
        }
        return out;
    }

    @Override
    public BookedPromo bookedPromo(int businessId, List<Long> appointmentIds) {
        for (Long id : appointmentIds) {
            BookedPromo p = jdbc.query(
                    "SELECT promo_code, promo_reserved FROM appointments WHERE id = ? AND business_id = ?",
                    rs -> rs.next() && rs.getString(1) != null ? new BookedPromo(rs.getString(1), rs.getBoolean(2)) : null,
                    id, businessId);
            if (p != null) return p;
        }
        return null;
    }

    @Override
    public BigDecimal promoDiscount(int businessId, BookedPromo promo, BigDecimal subtotal) {
        try {
            return promo.reserved()
                    ? promoApi.discountForReserved(businessId, promo.code(), subtotal)
                    : promoApi.discountFor(businessId, promo.code(), subtotal);
        } catch (ResponseStatusException invalid) {
            // A code that no longer applies prices at full; the sale itself still refuses it loudly.
            return BigDecimal.ZERO;
        }
    }

    @Override
    public BigDecimal depositPaid(int businessId, List<Long> appointmentIds) {
        return sum("SELECT COALESCE(deposit_amount, 0) FROM appointments WHERE id = ? AND business_id = ? "
                + "AND deposit_paid = true", businessId, appointmentIds);
    }

    @Override
    public BigDecimal prepaidOnline(int businessId, List<Long> appointmentIds) {
        return sum("SELECT COALESCE(SUM(p.amount), 0) FROM appointment_prepayments p "
                + "JOIN appointments a ON a.id = p.appointment_id WHERE p.appointment_id = ? AND a.business_id = ? "
                + "AND p.refunded_at IS NULL AND p.settled_sale_id IS NULL", businessId, appointmentIds);
    }

    @Override
    public BigDecimal bookedPointsValue(int businessId, List<Long> appointmentIds) {
        return sum("SELECT COALESCE(points_value, 0) FROM appointments WHERE id = ? AND business_id = ? "
                + "AND points_reserved > 0 AND NOT points_settled AND NOT points_released", businessId, appointmentIds);
    }

    @Override
    public BigDecimal walletCredit(long clientId) {
        return balances.credit(clientId);
    }

    @Override
    public BigDecimal debt(long clientId) {
        return balances.outstanding(clientId);
    }

    @Override
    public long pointsBalance(int businessId, long clientId) {
        return loyaltyApi.pointsBalance(businessId, clientId);
    }

    @Override
    public BigDecimal pointsWorth(long points) {
        return loyaltyApi.pointsWorth(points);
    }

    @Override
    public BigDecimal giftCardBalance(int businessId, String code) {
        return storedValue.requireUsableGiftCard(businessId, code);
    }

    @Override
    public Instant now() {
        return Instant.now();
    }

    private BigDecimal sum(String sql, int businessId, List<Long> ids) {
        BigDecimal total = BigDecimal.ZERO;
        for (Long id : ids) {
            List<BigDecimal> v = jdbc.queryForList(sql, BigDecimal.class, id, businessId);
            for (BigDecimal b : v) if (b != null) total = total.add(b);
        }
        return total;
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}

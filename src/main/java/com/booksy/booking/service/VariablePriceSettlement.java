package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * A FROM / RANGE service is booked at its minimum: the real price is only known once the work
 * is done, and the till is where the salon types it. Revenue reports, staff targets, client
 * spend and the revenue plan all read {@code appointments.price}, so a visit sold for 45 that
 * was booked "from 30" kept reporting 30 for ever. When the visit is settled, the price the
 * till charged for it becomes the appointment's price.
 *
 * <p>Only FROM / RANGE visits are touched: a FIXED visit's price is already what it costs, and
 * the till's own discounts live on the sale, not on the booking.
 */
final class VariablePriceSettlement {

    private VariablePriceSettlement() {}

    /** One till line: which booking it is (when the till said), the service, the line total. */
    record Line(Long appointmentId, Long serviceId, String serviceType, BigDecimal amount) {}

    /** @return how many appointments got their final price. */
    static int syncFinalPrices(JdbcTemplate jdbc, long businessId, Collection<Long> appointmentIds, List<Line> lines) {
        if (appointmentIds == null || appointmentIds.isEmpty() || lines == null || lines.isEmpty()) return 0;
        List<Line> unused = new ArrayList<>(lines);
        int updated = 0;
        for (Long apptId : appointmentIds) {
            if (apptId == null) continue;
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT a.service_id, s.price_type FROM appointments a JOIN services s ON s.id = a.service_id "
                            + "WHERE a.id = ? AND a.business_id = ?",
                    apptId, businessId);
            if (rows.isEmpty() || !isVariable(rows.get(0).get("price_type"))) continue;
            Long serviceId = rows.get(0).get("service_id") == null
                    ? null : ((Number) rows.get(0).get("service_id")).longValue();
            Line match = null;
            for (Line l : unused) {
                if (apptId.equals(l.appointmentId())) { match = l; break; }
            }
            if (match == null && serviceId != null) {
                for (Line l : unused) {
                    if (l.appointmentId() == null && serviceId.equals(l.serviceId())
                            && !"PRODUCT".equalsIgnoreCase(l.serviceType())) { match = l; break; }
                }
            }
            if (match == null || match.amount() == null || match.amount().signum() < 0) continue;
            unused.remove(match);
            updated += jdbc.update("UPDATE appointments SET price = ?, updated_at = NOW() WHERE id = ? AND business_id = ?",
                    match.amount(), apptId, businessId);
        }
        return updated;
    }

    static boolean isVariable(Object priceType) {
        return priceType != null && ("FROM".equalsIgnoreCase(priceType.toString())
                || "RANGE".equalsIgnoreCase(priceType.toString()));
    }
}

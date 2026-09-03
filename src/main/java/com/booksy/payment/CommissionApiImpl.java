package com.booksy.payment;

import com.booksy.payment.api.CommissionApi;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * Applies {@code commission_rules} to sold lines and inserts {@code commissions}
 * rows (#59). Rule precedence, most specific first:
 *   staff + service  >  staff + category  >  staff (any)  >  business default (staff_id IS NULL)
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class CommissionApiImpl implements CommissionApi {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional
    public int recordSaleCommissions(long businessId, Long saleId, Long appointmentId, List<SaleLine> lines) {
        if (lines == null || lines.isEmpty()) return 0;
        int written = 0;
        for (SaleLine line : lines) {
            if (line.staffId() == null || line.saleAmount() == null || line.saleAmount().signum() <= 0) continue;
            try {
                Map<String, Object> rule = bestRule(businessId, line);
                if (rule == null) continue;
                BigDecimal amount = commissionAmount(rule, line.saleAmount());
                jdbc.update(
                        "INSERT INTO commissions (business_id, staff_id, appointment_id, service_id, sale_id, " +
                        "category, sale_amount, commission_amount, status, commission_date) " +
                        "VALUES (?,?,?,?,?,?,?,?, 'PENDING', CURRENT_DATE)",
                        businessId, line.staffId(), appointmentId, line.serviceId(), saleId,
                        line.category() != null ? line.category() : "SERVICES",
                        line.saleAmount(), amount);
                written++;
            } catch (Exception e) {
                log.warn("Commission calc failed for sale {} staff {}: {}", saleId, line.staffId(), e.toString());
            }
        }
        return written;
    }

    private Map<String, Object> bestRule(long businessId, SaleLine line) {
        List<Map<String, Object>> candidates = jdbc.queryForList(
                "SELECT * FROM commission_rules WHERE business_id = ? AND is_active = true " +
                "AND (staff_id = ? OR staff_id IS NULL) " +
                "AND (service_id = ? OR service_id IS NULL) " +
                "AND (category = ? OR category IN ('DEFAULT','SERVICES') OR category IS NULL)",
                businessId, line.staffId(), line.serviceId(),
                line.category() != null ? line.category() : "SERVICES");

        return candidates.stream().max((a, b) -> Integer.compare(specificity(a, line), specificity(b, line)))
                .orElse(null);
    }

    private static int specificity(Map<String, Object> rule, SaleLine line) {
        Long ruleStaff = asLong(rule.get("staff_id"));
        Long ruleService = asLong(rule.get("service_id"));
        int score = 0;
        if (ruleStaff != null && ruleStaff.equals(line.staffId())) score += 4;
        if (ruleService != null && ruleService.equals(line.serviceId())) score += 2;
        Object cat = rule.get("category");
        if (line.category() != null && line.category().equalsIgnoreCase(String.valueOf(cat))) score += 1;
        return score;
    }

    private static BigDecimal commissionAmount(Map<String, Object> rule, BigDecimal saleAmount) {
        BigDecimal value = rule.get("value") instanceof BigDecimal v ? v : new BigDecimal(String.valueOf(rule.get("value")));
        String type = String.valueOf(rule.get("type"));
        BigDecimal amount = "FIXED".equalsIgnoreCase(type)
                ? value
                : saleAmount.multiply(value).divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        return amount.max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
    }

    private static Long asLong(Object v) {
        return v == null ? null : ((Number) v).longValue();
    }
}

package com.booksy.business.service;

import java.math.BigDecimal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.business.api.BusinessPolicyApi;

/** JDBC read of {@link BusinessPolicyApi} over the {@code businesses} / {@code services} columns added in V41. */
@Service
public class BusinessPolicyApiImpl implements BusinessPolicyApi {

    private final JdbcTemplate jdbc;

    public BusinessPolicyApiImpl(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public BigDecimal depositPercent(long businessId, Long serviceId) {
        BigDecimal pct = null;
        if (serviceId != null) {
            pct = jdbc.query(
                    "SELECT deposit_percent FROM services WHERE id = ? AND business_id = ?",
                    rs -> rs.next() ? rs.getBigDecimal(1) : null, serviceId, businessId);
        }
        if (pct == null) {
            pct = jdbc.query("SELECT deposit_percent FROM businesses WHERE id = ?",
                    rs -> rs.next() ? rs.getBigDecimal(1) : null, businessId);
        }
        return pct != null ? pct : BigDecimal.ZERO;
    }

    @Override
    public BigDecimal cancellationFee(long businessId, long hoursBeforeStart) {
        CancellationPolicy p = cancellationPolicy(businessId);
        return p.windowHours() > 0 && hoursBeforeStart < p.windowHours() ? p.lateFee() : BigDecimal.ZERO;
    }

    @Override
    public CancellationPolicy cancellationPolicy(long businessId) {
        return jdbc.query(
                "SELECT cancellation_window_hours, late_cancellation_fee FROM businesses WHERE id = ?",
                rs -> {
                    if (!rs.next()) {
                        return new CancellationPolicy(0, BigDecimal.ZERO);
                    }
                    BigDecimal fee = rs.getBigDecimal(2);
                    return new CancellationPolicy(rs.getInt(1), fee != null ? fee : BigDecimal.ZERO);
                }, businessId);
    }
}

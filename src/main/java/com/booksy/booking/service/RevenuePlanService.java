package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W5-06: the salon's revenue plan per month, against the revenue the month brought in. The
 * actual is the same figure the analytics revenue report uses: the price of every booking that
 * was not cancelled, by appointment date.
 */
@Service
@RequiredArgsConstructor
public class RevenuePlanService {

    private final JdbcTemplate jdbc;

    @Transactional(readOnly = true)
    public List<Map<String, Object>> year(long businessId, int year) {
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate to = from.plusYears(1);
        Map<String, Object> plans = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT to_char(month, 'YYYY-MM') AS \"month\", amount AS \"plan\" FROM revenue_plans "
                + "WHERE business_id = ? AND month >= ? AND month < ?", businessId, from, to)) {
            plans.put((String) r.get("month"), r.get("plan"));
        }
        Map<String, Object> actuals = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT to_char(appointment_date, 'YYYY-MM') AS \"month\", COALESCE(SUM(price), 0) AS \"actual\" "
                + "FROM salon_appointments WHERE business_id = ? AND appointment_date >= ? AND appointment_date < ? "
                + "AND status <> 'CANCELLED' GROUP BY 1", businessId, from, to)) {
            actuals.put((String) r.get("month"), r.get("actual"));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int m = 1; m <= 12; m++) {
            String key = YearMonth.of(year, m).toString();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("month", key);
            row.put("plan", plans.getOrDefault(key, BigDecimal.ZERO));
            row.put("actual", actuals.getOrDefault(key, BigDecimal.ZERO));
            out.add(row);
        }
        return out;
    }

    @Transactional
    public void set(long businessId, YearMonth month, BigDecimal amount) {
        if (amount == null || amount.signum() < 0 || amount.compareTo(new BigDecimal("99999999")) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The plan is out of range");
        }
        jdbc.update(
                "INSERT INTO revenue_plans (business_id, month, amount) VALUES (?, ?, ?) "
                + "ON CONFLICT (business_id, month) DO UPDATE SET amount = EXCLUDED.amount, updated_at = NOW()",
                businessId, month.atDay(1), amount.setScale(2));
    }
}

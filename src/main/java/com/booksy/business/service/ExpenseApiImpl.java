package com.booksy.business.service;

import java.util.HashMap;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.booksy.business.api.ExpenseApi;
import com.booksy.business.records.ExpenseService;

@Service
@RequiredArgsConstructor
public class ExpenseApiImpl implements ExpenseApi {

    private final ExpenseService expenses;

    @Override
    public long record(long businessId, ExpenseEntry entry) {
        Map<String, Object> body = new HashMap<>();
        body.put("category", entry.category());
        body.put("description", entry.description());
        body.put("amount", entry.amount());
        body.put("spentOn", entry.spentOn().toString());
        body.put("paymentMethod", entry.paymentMethod());
        return ((Number) expenses.add(businessId, body).get("id")).longValue();
    }
}

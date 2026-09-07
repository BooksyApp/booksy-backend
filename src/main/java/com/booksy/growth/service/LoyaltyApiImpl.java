package com.booksy.growth.service;

import java.math.BigDecimal;

import org.springframework.stereotype.Service;

import com.booksy.growth.api.LoyaltyApi;

@Service
public class LoyaltyApiImpl implements LoyaltyApi {

    private final LoyaltyService loyalty;

    public LoyaltyApiImpl(LoyaltyService loyalty) {
        this.loyalty = loyalty;
    }

    @Override
    public long earnForSale(long businessId, long clientId, BigDecimal amountSpent, Long saleId, Long appointmentId) {
        return loyalty.earn(businessId, clientId, amountSpent, saleId, appointmentId);
    }

    @Override
    public long creditPoints(long businessId, long clientId, long points, String reason) {
        return loyalty.credit(businessId, clientId, points, reason);
    }

    @Override
    public int recordVisit(long businessId, long clientId) {
        return loyalty.recordVisit(businessId, clientId);
    }

    @Override
    public boolean consumeVisitReward(long businessId, long clientId) {
        return loyalty.consumeVisitReward(businessId, clientId);
    }
}

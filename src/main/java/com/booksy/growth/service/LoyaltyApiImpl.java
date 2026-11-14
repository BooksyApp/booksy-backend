package com.booksy.growth.service;

import java.math.BigDecimal;

import org.springframework.stereotype.Service;

import com.booksy.growth.api.LoyaltyApi;

@Service
public class LoyaltyApiImpl implements LoyaltyApi {

    private final LoyaltyService loyalty;
    private final LoyaltyCardService cards;

    public LoyaltyApiImpl(LoyaltyService loyalty, LoyaltyCardService cards) {
        this.loyalty = loyalty;
        this.cards = cards;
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
        // Both schemes: the legacy business-wide stamp count, and every live card this
        // client holds. A salon running cards should not also need the old setting.
        cards.recordVisit(businessId, clientId);
        return loyalty.recordVisit(businessId, clientId);
    }

    @Override
    public boolean consumeVisitReward(long businessId, long clientId) {
        return cards.consumeReward(businessId, clientId) || loyalty.consumeVisitReward(businessId, clientId);
    }

    @Override
    public BigDecimal redeemPoints(long businessId, long clientId, long points) {
        return loyalty.redeem(businessId, clientId, points);
    }

    @Override
    public long pointsBalance(long businessId, long clientId) {
        return loyalty.balance(businessId, clientId);
    }

    @Override
    public BigDecimal pointsWorth(long points) {
        return LoyaltyService.worth(points);
    }

    @Override
    public void reservePointsForBooking(long businessId, long clientId, long points, long appointmentId) {
        loyalty.reserveForBooking(businessId, clientId, points, appointmentId);
    }
}

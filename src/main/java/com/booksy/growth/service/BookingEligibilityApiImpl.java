package com.booksy.growth.service;

import org.springframework.stereotype.Service;

import com.booksy.growth.api.BookingEligibilityApi;

@Service
public class BookingEligibilityApiImpl implements BookingEligibilityApi {

    private final NoShowGuardService noShow;

    public BookingEligibilityApiImpl(NoShowGuardService noShow) {
        this.noShow = noShow;
    }

    @Override
    public boolean onlineBookingBlocked(long businessId, String clientEmail) {
        return noShow.blocked(businessId, clientEmail);
    }

    @Override
    public boolean clientBlocked(long businessId, String clientEmail) {
        return noShow.salonBlocked(businessId, clientEmail);
    }
}

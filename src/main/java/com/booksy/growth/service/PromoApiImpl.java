package com.booksy.growth.service;

import java.math.BigDecimal;

import org.springframework.stereotype.Service;

import com.booksy.growth.api.PromoApi;

@Service
public class PromoApiImpl implements PromoApi {

    private final PromoService promos;

    public PromoApiImpl(PromoService promos) {
        this.promos = promos;
    }

    @Override
    public BigDecimal discountFor(long businessId, String code, BigDecimal subtotal) {
        return promos.validate(businessId, code, subtotal);
    }

    @Override
    public void markUsed(long businessId, String code) {
        promos.consume(businessId, code);
    }

    @Override
    public BigDecimal discountForReserved(long businessId, String code, BigDecimal subtotal) {
        return promos.discountForReserved(businessId, code, subtotal);
    }

    @Override
    public boolean reserve(long businessId, String code) {
        return promos.reserve(businessId, code);
    }
}

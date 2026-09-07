package com.booksy.growth.service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import com.booksy.growth.api.StoredValueApi;

@Service
@RequiredArgsConstructor
public class StoredValueApiImpl implements StoredValueApi {

    private final GiftCardService giftCards;
    private final PackageService packages;

    @Override
    public BigDecimal redeemGiftCard(long businessId, String code, BigDecimal amount) {
        // get(code, businessId) is the tenant check: a card belongs to the salon that
        // issued it, and one salon must not be able to spend another's.
        giftCards.get(code, businessId);
        Map<String, Object> card = giftCards.redeem(code, amount);
        Object balance = card.get("balance");
        return balance instanceof BigDecimal b ? b : BigDecimal.ZERO;
    }

    @Override
    public Optional<Long> consumePackageSession(long clientId, Long serviceId) {
        return packages.consumeSession(clientId, serviceId);
    }
}

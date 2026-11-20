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
    private final MembershipService memberships;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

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

    @Override
    public Optional<Integer> consumeMembershipBenefit(long clientId, Long serviceId) {
        return memberships.consumeBenefit(clientId, serviceId);
    }

    @Override
    public long sellPackage(long businessId, long clientId, long packageId) {
        return ((Number) packages.buy(businessId, clientId, packageId).get("id")).longValue();
    }

    @Override
    public long enrolInMembership(long clientId, long membershipId) {
        return memberships.enrol(clientId, membershipId);
    }

    @Override
    public long issueOnlineGiftCard(long businessId, BigDecimal amount, String recipientEmail, long orderId) {
        return giftCards.issueOnline(businessId, amount, recipientEmail, orderId);
    }

    @Override
    public String giftCardCode(long giftCardId) {
        return jdbc.queryForObject("SELECT code FROM gift_cards WHERE id = ?", String.class, giftCardId);
    }

    @Override
    public String issueGiftCard(long businessId, Long clientId, BigDecimal amount) {
        // Issued to the buyer's own email so it lands in their app wallet without anyone
        // having to type a code. A walk-in with no client record still gets a card, it
        // just has no owner until someone types the code.
        String email = null;
        if (clientId != null) {
            java.util.List<String> found = jdbc.queryForList(
                    "SELECT email FROM clients WHERE id = ?", String.class, clientId);
            if (!found.isEmpty()) email = found.get(0);
        }
        Map<String, Object> card = giftCards.issue(businessId, amount, email, null);
        return String.valueOf(card.get("code"));
    }

    @Override
    public BigDecimal requireUsableGiftCard(long businessId, String code) {
        return giftCards.requireUsable(businessId, code);
    }

    @Override
    public BigDecimal chargeGiftCardUpTo(long businessId, String code, BigDecimal max) {
        return giftCards.chargeUpTo(businessId, code, max);
    }

    @Override
    public void refundGiftCard(long businessId, String code, BigDecimal amount) {
        giftCards.get(code, businessId);   // tenant check: one salon must not credit another's card
        giftCards.refund(code, amount);
    }

    @Override
    public java.util.List<String> spendableGiftCards(long businessId, String email) {
        return giftCards.spendableCodes(businessId, email);
    }
}

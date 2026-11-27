package com.booksy.subscription.service;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.subscription.api.SalonSubscriptionApi;

/** {@link SalonSubscriptionApi} over {@code business_subscriptions}. */
@Service
@RequiredArgsConstructor
public class SalonSubscriptionApiImpl implements SalonSubscriptionApi {

    private final JdbcTemplate jdbc;

    @Override
    @Transactional(readOnly = true)
    public boolean willStillCharge(long businessId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM business_subscriptions WHERE business_id = ? "
                + "AND stripe_subscription_id IS NOT NULL AND status IN ('TRIALING', 'ACTIVE', 'PAST_DUE') "
                + "AND NOT cancel_at_period_end", Integer.class, businessId);
        return n != null && n > 0;
    }
}

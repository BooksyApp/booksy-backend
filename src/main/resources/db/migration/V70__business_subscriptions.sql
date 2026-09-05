-- #295: no platform subscription/billing model existed at all — Booksy had no way
-- to track whether a business is on a paid plan, trialing, or lapsed. This is the
-- engineering scaffold only: the data model + Stripe Billing (subscriptions, not
-- one-off charges) mechanism. Actual price points and which features are gated per
-- tier are a business/pricing decision deferred to config (stripe.billing.plans.*),
-- not a schema or code change.
CREATE TABLE business_subscriptions (
    id BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL UNIQUE,
    plan_key VARCHAR(100) NOT NULL,
    status VARCHAR(20) NOT NULL,   -- TRIALING, ACTIVE, PAST_DUE, CANCELLED
    stripe_customer_id VARCHAR(255),
    stripe_subscription_id VARCHAR(255) UNIQUE,
    current_period_end TIMESTAMP,
    created_at TIMESTAMP NOT NULL DEFAULT now(),
    updated_at TIMESTAMP NOT NULL DEFAULT now()
);

CREATE INDEX idx_business_subscriptions_stripe_subscription_id ON business_subscriptions (stripe_subscription_id)
    WHERE stripe_subscription_id IS NOT NULL;

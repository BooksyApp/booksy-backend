-- One sale, several tenders. The sale row could hold exactly one payment method plus a
-- cash/card split, so "20 left on a gift card, 80 on cash" had to be rung up as two sales
-- and "this service is on the client's membership, that one is paid for" could not be
-- rung up at all.
CREATE TABLE IF NOT EXISTS sale_payments (
    id         BIGSERIAL PRIMARY KEY,
    sale_id    BIGINT        NOT NULL REFERENCES sales (id) ON DELETE CASCADE,
    method     VARCHAR(24)   NOT NULL,
    amount     NUMERIC(10,2) NOT NULL,
    -- The gift card code, the membership id, or the number of points spent, depending on
    -- the method. Kept as text because it is a receipt detail, not a foreign key.
    reference  VARCHAR(64),
    created_at TIMESTAMP     NOT NULL DEFAULT now(),

    CONSTRAINT chk_sale_payment_method CHECK (method IN
        ('CASH','CARD_TERMINAL','CHECK','GIFT_CARD','PACKAGE','MEMBERSHIP','POINTS','VISIT_REWARD')),
    CONSTRAINT chk_sale_payment_amount CHECK (amount >= 0)
);
CREATE INDEX IF NOT EXISTS idx_sale_payments_sale ON sale_payments (sale_id);

-- Which benefit paid for a line, so a basket can mix "free on the membership" with
-- "80 zl on the card" and the receipt says which was which.
ALTER TABLE sale_items ADD COLUMN IF NOT EXISTS covered_by VARCHAR(24);

-- The stamp card: come N times, the next one is free. Distinct from points-per-spend,
-- which is already on businesses.loyalty_points_per_unit — a salon can run either or both.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS loyalty_visits_for_reward INTEGER;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS loyalty_reward_service_id BIGINT;

ALTER TABLE loyalty_accounts ADD COLUMN IF NOT EXISTS visits_count       INTEGER NOT NULL DEFAULT 0;
ALTER TABLE loyalty_accounts ADD COLUMN IF NOT EXISTS rewards_available  INTEGER NOT NULL DEFAULT 0;
ALTER TABLE loyalty_accounts ADD COLUMN IF NOT EXISTS rewards_used       INTEGER NOT NULL DEFAULT 0;

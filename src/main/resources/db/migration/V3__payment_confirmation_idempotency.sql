-- #61: a double-submitted POST /api/payment-confirmation must not create two sales.
-- The caller supplies an Idempotency-Key; the first request for a key records the
-- resulting sale here, and a replay returns that same sale instead of inserting again.
CREATE TABLE payment_confirmations (
    idempotency_key VARCHAR(255) PRIMARY KEY,
    sale_id         BIGINT,
    total_amount    DECIMAL(10, 2),
    business_id     BIGINT,
    created_at      TIMESTAMP DEFAULT NOW()
);

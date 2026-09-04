-- #238 / #242: refunds. Capture the Stripe PaymentIntent when a booking is paid so a
-- later refund can target it, and record every refund issued.
-- (V40 is deliberately ahead of the contiguous run so parallel feature branches don't
--  collide on a version number; Flyway applies it after whatever lands in between.)

ALTER TABLE appointments ADD COLUMN IF NOT EXISTS stripe_payment_intent VARCHAR(255);

CREATE TABLE IF NOT EXISTS refunds (
    id                BIGSERIAL PRIMARY KEY,
    business_id       BIGINT,
    booking_id        BIGINT,
    sale_id           BIGINT,
    amount            NUMERIC(10, 2) NOT NULL,
    currency          VARCHAR(3),
    stripe_refund_id  VARCHAR(255),
    reason            VARCHAR(255),
    status            VARCHAR(20) NOT NULL DEFAULT 'COMPLETED',
    created_at        TIMESTAMP   NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_refunds_amount_non_negative CHECK (amount >= 0)
);

CREATE INDEX IF NOT EXISTS idx_refunds_booking_id ON refunds (booking_id);
CREATE INDEX IF NOT EXISTS idx_refunds_sale_id    ON refunds (sale_id);
CREATE INDEX IF NOT EXISTS idx_refunds_business   ON refunds (business_id);

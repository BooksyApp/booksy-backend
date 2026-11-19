-- FG-W6 (Stripe, test mode first): payment links, cancellation-fee collection, online refunds.

-- FG-W6-04: a link the salon sends (WhatsApp / QR) so a customer can pay a booking from their
-- own phone. The amount is worked out on the server when the link is made and again when the
-- customer opens Checkout; nothing about the price ever comes from the client.
CREATE TABLE IF NOT EXISTS payment_links (
    id                BIGSERIAL PRIMARY KEY,
    public_id         UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id       BIGINT         NOT NULL,
    appointment_id    BIGINT         NOT NULL REFERENCES appointments (id) ON DELETE CASCADE,
    amount            NUMERIC(10, 2) NOT NULL CHECK (amount > 0),
    currency          VARCHAR(3)     NOT NULL,
    status            VARCHAR(12)    NOT NULL DEFAULT 'OPEN',   -- OPEN | PAID | CANCELLED
    stripe_session_id VARCHAR(255),
    created_by        BIGINT,
    created_at        TIMESTAMP      NOT NULL DEFAULT NOW(),
    expires_at        TIMESTAMP      NOT NULL,
    paid_at           TIMESTAMP,
    CONSTRAINT chk_payment_link_status CHECK (status IN ('OPEN', 'PAID', 'CANCELLED'))
);
CREATE INDEX IF NOT EXISTS idx_payment_links_appt ON payment_links (appointment_id);

-- FG-W6-02: what became of the late-cancellation fee. RETAINED = kept out of the deposit,
-- CHARGED = taken from the saved card (alone or on top of the deposit), OWED = the policy
-- applied but nothing could be collected online (no deposit, no card, or Stripe off).
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS cancellation_fee_status    VARCHAR(10);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS cancellation_fee_collected NUMERIC(10, 2) NOT NULL DEFAULT 0;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS cancellation_fee_intent    VARCHAR(255);

-- FG-W6-08: a till refund of an online-paid sale goes back through the Stripe Refund API.
ALTER TABLE sale_refunds ADD COLUMN IF NOT EXISTS stripe_refund_id VARCHAR(255);
ALTER TABLE sale_refunds DROP CONSTRAINT IF EXISTS chk_sale_refund_method;
ALTER TABLE sale_refunds ADD CONSTRAINT chk_sale_refund_method
    CHECK (method IN ('CASH', 'CARD_TERMINAL', 'CHECK', 'GIFT_CARD', 'ONLINE'));
ALTER TABLE sale_payments DROP CONSTRAINT IF EXISTS chk_sale_payment_method;
ALTER TABLE sale_payments ADD CONSTRAINT chk_sale_payment_method CHECK (method IN
    ('CASH','CARD_TERMINAL','CHECK','GIFT_CARD','PACKAGE','MEMBERSHIP','POINTS','VISIT_REWARD','PREPAID','ONLINE'));

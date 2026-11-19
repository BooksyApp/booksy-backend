-- Prices live only in booqi (admin). The payment provider holds no catalogue: every charge passes its
-- amount inline at checkout. So the plan-sync columns go, and per-salon overrides + one-off charges arrive.

ALTER TABLE billing_plans DROP COLUMN IF EXISTS provider_product_id;
ALTER TABLE billing_plans DROP COLUMN IF EXISTS provider_price_id;
ALTER TABLE billing_plans DROP COLUMN IF EXISTS provider_price_amount;
ALTER TABLE billing_plans DROP COLUMN IF EXISTS provider_price_currency;
ALTER TABLE billing_plans DROP COLUMN IF EXISTS synced_at;
ALTER TABLE billing_plans DROP COLUMN IF EXISTS sync_error;

-- A salon's own price for a plan (monthly), a promotion package or a message pack. It wins over the
-- per-country default. ref_id is the internal id of the plan / package / pack it overrides.
CREATE TABLE IF NOT EXISTS salon_price_overrides (
    id          BIGSERIAL      PRIMARY KEY,
    business_id BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    kind        VARCHAR(16)    NOT NULL CHECK (kind IN ('PLAN', 'PROMO_PACKAGE', 'MESSAGE_PACK')),
    ref_id      BIGINT         NOT NULL,
    amount      NUMERIC(10, 2) NOT NULL CHECK (amount >= 0),
    currency    VARCHAR(3)     NOT NULL,
    set_by      VARCHAR(255),
    created_at  TIMESTAMP      NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMP      NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_salon_price_override UNIQUE (business_id, kind, ref_id)
);

-- One-off charge an admin raises against a salon: description + amount + currency, optionally
-- buying promoted placement for promotion_days. The salon pays it from the hub billing page.
CREATE TABLE IF NOT EXISTS billing_custom_charges (
    id                  BIGSERIAL      PRIMARY KEY,
    public_id           UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id         BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    description         VARCHAR(200)   NOT NULL,
    amount              NUMERIC(10, 2) NOT NULL CHECK (amount > 0),
    currency            VARCHAR(3)     NOT NULL,
    promotion_days      INTEGER        CHECK (promotion_days IS NULL OR promotion_days BETWEEN 1 AND 365),
    status              VARCHAR(10)    NOT NULL DEFAULT 'PENDING',   -- PENDING | PAID | CANCELLED
    provider_session_id VARCHAR(255),
    provider_payment_id VARCHAR(255),
    created_by          VARCHAR(255),
    created_at          TIMESTAMP      NOT NULL DEFAULT NOW(),
    emailed_at          TIMESTAMP,
    paid_at             TIMESTAMP,
    CONSTRAINT chk_custom_charge_status CHECK (status IN ('PENDING', 'PAID', 'CANCELLED'))
);
CREATE INDEX IF NOT EXISTS idx_custom_charges_business ON billing_custom_charges (business_id, created_at DESC);

-- Test-provider only: Stripe cannot bill AZN, so the Stripe provider converts AZN to EUR at this rate.
-- The domain (records, admin, hub) keeps AZN.
INSERT INTO platform_settings (key, value) VALUES ('billing.azn_eur_rate', '0.50') ON CONFLICT (key) DO NOTHING;

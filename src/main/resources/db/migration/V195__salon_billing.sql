-- Salon -> booqi billing (provider-neutral; Stripe test mode is the first provider).
-- Plans, promotion packages and message packs are priced per country by the ops admin.
-- Provider ids (provider_*) are references only: the provider can be swapped without a schema change.

CREATE TABLE IF NOT EXISTS billing_plans (
    id                      BIGSERIAL      PRIMARY KEY,
    public_id               UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    country_code            VARCHAR(2)     NOT NULL REFERENCES supported_countries (code),
    plan_key                VARCHAR(32)    NOT NULL,
    name_az                 VARCHAR(80)    NOT NULL,
    name_en                 VARCHAR(80),
    name_ru                 VARCHAR(80),
    monthly_price           NUMERIC(10, 2) NOT NULL CHECK (monthly_price >= 0),
    currency                VARCHAR(3)     NOT NULL,
    trial_days              INTEGER        NOT NULL DEFAULT 0 CHECK (trial_days BETWEEN 0 AND 90),
    max_staff               INTEGER        CHECK (max_staff IS NULL OR max_staff > 0),
    features                JSONB          NOT NULL DEFAULT '{}'::jsonb,   -- {"az":[..],"en":[..],"ru":[..]}
    active                  BOOLEAN        NOT NULL DEFAULT TRUE,
    sort_order              INTEGER        NOT NULL DEFAULT 0,
    provider                VARCHAR(20)    NOT NULL DEFAULT 'stripe',
    provider_product_id     VARCHAR(255),
    provider_price_id       VARCHAR(255),
    provider_price_amount   NUMERIC(10, 2),
    provider_price_currency VARCHAR(3),
    synced_at               TIMESTAMP,
    sync_error              VARCHAR(500),
    created_at              TIMESTAMP      NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMP      NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_billing_plans_country_key UNIQUE (country_code, plan_key)
);

ALTER TABLE business_subscriptions ADD COLUMN IF NOT EXISTS plan_id BIGINT REFERENCES billing_plans (id);
ALTER TABLE business_subscriptions ADD COLUMN IF NOT EXISTS trial_end TIMESTAMP;
ALTER TABLE business_subscriptions ADD COLUMN IF NOT EXISTS cancel_at_period_end BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE business_subscriptions ADD COLUMN IF NOT EXISTS past_due_since TIMESTAMP;
ALTER TABLE business_subscriptions ADD COLUMN IF NOT EXISTS grace_until TIMESTAMP;
ALTER TABLE business_subscriptions ADD COLUMN IF NOT EXISTS action_required BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE business_subscriptions ADD COLUMN IF NOT EXISTS provider VARCHAR(20) NOT NULL DEFAULT 'stripe';
ALTER TABLE business_subscriptions ALTER COLUMN status TYPE VARCHAR(20);

-- One provider customer per salon: subscription, packs, promotion and commission share it so a
-- salon gets one invoice and one card.
CREATE TABLE IF NOT EXISTS business_billing_customers (
    business_id          BIGINT       PRIMARY KEY REFERENCES businesses (id) ON DELETE CASCADE,
    provider             VARCHAR(20)  NOT NULL DEFAULT 'stripe',
    provider_customer_id VARCHAR(255) NOT NULL,
    created_at           TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_business_billing_customer
    ON business_billing_customers (provider, provider_customer_id);

-- Invoice mirror, filled from webhooks; the hub shows history from here.
CREATE TABLE IF NOT EXISTS billing_invoices (
    id                  BIGSERIAL      PRIMARY KEY,
    public_id           UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id         BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    provider            VARCHAR(20)    NOT NULL DEFAULT 'stripe',
    provider_invoice_id VARCHAR(255)   NOT NULL UNIQUE,
    number              VARCHAR(64),
    status              VARCHAR(16)    NOT NULL DEFAULT 'OPEN',  -- DRAFT OPEN PAID VOID UNCOLLECTIBLE
    amount_due          NUMERIC(12, 2) NOT NULL DEFAULT 0,
    amount_paid         NUMERIC(12, 2) NOT NULL DEFAULT 0,
    currency            VARCHAR(3)     NOT NULL,
    period_start        TIMESTAMP,
    period_end          TIMESTAMP,
    hosted_url          VARCHAR(600),
    pdf_url             VARCHAR(600),
    attempt_count       INTEGER        NOT NULL DEFAULT 0,
    created_at          TIMESTAMP      NOT NULL DEFAULT NOW(),
    paid_at             TIMESTAMP,
    updated_at          TIMESTAMP      NOT NULL DEFAULT NOW()
);
CREATE INDEX IF NOT EXISTS idx_billing_invoices_business ON billing_invoices (business_id, created_at DESC);

-- Paid promotion: fixed packages per country (duration + price). Replaces the free is_promoted switch.
CREATE TABLE IF NOT EXISTS promotion_packages (
    id           BIGSERIAL      PRIMARY KEY,
    public_id    UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    country_code VARCHAR(2)     NOT NULL REFERENCES supported_countries (code),
    name_az      VARCHAR(80)    NOT NULL,
    name_en      VARCHAR(80),
    name_ru      VARCHAR(80),
    days         INTEGER        NOT NULL CHECK (days BETWEEN 1 AND 365),
    price        NUMERIC(10, 2) NOT NULL CHECK (price > 0),
    currency     VARCHAR(3)     NOT NULL,
    active       BOOLEAN        NOT NULL DEFAULT TRUE,
    sort_order   INTEGER        NOT NULL DEFAULT 0,
    created_at   TIMESTAMP      NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMP      NOT NULL DEFAULT NOW()
);

ALTER TABLE salon_promotions ADD COLUMN IF NOT EXISTS package_id BIGINT REFERENCES promotion_packages (id);
ALTER TABLE salon_promotions ADD COLUMN IF NOT EXISTS source VARCHAR(12) NOT NULL DEFAULT 'PAID';
ALTER TABLE salon_promotions ADD COLUMN IF NOT EXISTS granted_by VARCHAR(255);
ALTER TABLE salon_promotions ADD COLUMN IF NOT EXISTS grant_note VARCHAR(255);
ALTER TABLE salon_promotions DROP CONSTRAINT IF EXISTS chk_salon_promotions_source;
ALTER TABLE salon_promotions ADD CONSTRAINT chk_salon_promotions_source CHECK (source IN ('PAID', 'FREE_GRANT'));

-- SMS / WhatsApp prepaid packs. Only the balance and the purchase exist: no provider sends yet.
CREATE TABLE IF NOT EXISTS message_packs (
    id           BIGSERIAL      PRIMARY KEY,
    public_id    UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    country_code VARCHAR(2)     NOT NULL REFERENCES supported_countries (code),
    channel      VARCHAR(10)    NOT NULL CHECK (channel IN ('WHATSAPP', 'SMS')),
    name_az      VARCHAR(80)    NOT NULL,
    name_en      VARCHAR(80),
    name_ru      VARCHAR(80),
    quantity     INTEGER        NOT NULL CHECK (quantity > 0),
    price        NUMERIC(10, 2) NOT NULL CHECK (price > 0),
    currency     VARCHAR(3)     NOT NULL,
    active       BOOLEAN        NOT NULL DEFAULT TRUE,
    sort_order   INTEGER        NOT NULL DEFAULT 0,
    created_at   TIMESTAMP      NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMP      NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS message_balances (
    business_id BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    channel     VARCHAR(10) NOT NULL CHECK (channel IN ('WHATSAPP', 'SMS')),
    balance     INTEGER     NOT NULL DEFAULT 0 CHECK (balance >= 0),
    updated_at  TIMESTAMP   NOT NULL DEFAULT NOW(),
    PRIMARY KEY (business_id, channel)
);

CREATE TABLE IF NOT EXISTS message_pack_purchases (
    id                  BIGSERIAL      PRIMARY KEY,
    public_id           UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id         BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    pack_id             BIGINT         REFERENCES message_packs (id),
    channel             VARCHAR(10)    NOT NULL,
    quantity            INTEGER        NOT NULL CHECK (quantity > 0),
    amount              NUMERIC(10, 2) NOT NULL,
    currency            VARCHAR(3)     NOT NULL,
    status              VARCHAR(10)    NOT NULL DEFAULT 'PENDING',   -- PENDING | PAID | EXPIRED
    provider_session_id VARCHAR(255),
    provider_payment_id VARCHAR(255),
    created_at          TIMESTAMP      NOT NULL DEFAULT NOW(),
    paid_at             TIMESTAMP,
    CONSTRAINT chk_message_pack_purchase_status CHECK (status IN ('PENDING', 'PAID', 'EXPIRED'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_message_pack_purchase_session
    ON message_pack_purchases (provider_session_id) WHERE provider_session_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_message_pack_purchases_business ON message_pack_purchases (business_id, created_at DESC);

-- Month-end marketplace commission. One statement per salon per month (the unique key is what makes
-- the job idempotent); each appointment can be commissioned once, ever.
CREATE TABLE IF NOT EXISTS commission_statements (
    id                BIGSERIAL      PRIMARY KEY,
    public_id         UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id       BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    period            DATE           NOT NULL,                     -- first day of the month
    country_code      VARCHAR(2),
    pct               NUMERIC(5, 2)  NOT NULL,
    bookings_count    INTEGER        NOT NULL,
    base_amount       NUMERIC(12, 2) NOT NULL,
    commission_amount NUMERIC(12, 2) NOT NULL,
    currency          VARCHAR(3)     NOT NULL,
    status            VARCHAR(10)    NOT NULL DEFAULT 'PENDING',   -- PENDING | INVOICED
    invoice_mode      VARCHAR(10),                                  -- ITEM | INVOICE
    provider_ref      VARCHAR(255),
    created_at        TIMESTAMP      NOT NULL DEFAULT NOW(),
    invoiced_at       TIMESTAMP,
    CONSTRAINT uq_commission_statement_month UNIQUE (business_id, period),
    CONSTRAINT chk_commission_statement_status CHECK (status IN ('PENDING', 'INVOICED'))
);

CREATE TABLE IF NOT EXISTS commission_statement_lines (
    id               BIGSERIAL      PRIMARY KEY,
    statement_id     BIGINT         NOT NULL REFERENCES commission_statements (id) ON DELETE CASCADE,
    appointment_id   BIGINT         NOT NULL UNIQUE,
    appointment_date DATE           NOT NULL,
    price            NUMERIC(12, 2) NOT NULL,
    commission       NUMERIC(12, 2) NOT NULL
);

-- Credits given to a salon's billing balance (referral free month). source_key makes each one happen once.
CREATE TABLE IF NOT EXISTS billing_credits (
    id           BIGSERIAL      PRIMARY KEY,
    business_id  BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    kind         VARCHAR(20)    NOT NULL,
    amount       NUMERIC(10, 2) NOT NULL CHECK (amount > 0),
    currency     VARCHAR(3)     NOT NULL,
    source_key   VARCHAR(120)   NOT NULL UNIQUE,
    provider_ref VARCHAR(255),
    created_at   TIMESTAMP      NOT NULL DEFAULT NOW()
);

-- Dunning grace period (days after a failed payment before the salon is shown as restricted).
INSERT INTO platform_settings (key, value) VALUES ('billing.grace_days', '7') ON CONFLICT (key) DO NOTHING;

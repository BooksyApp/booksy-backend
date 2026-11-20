-- booqi-wide customer wallet (behind platform flag wallet.enabled, default OFF).
-- One wallet per customer, owned by booqi, balance in AZN. Every movement is a row in
-- wallet_transactions; the balance column is changed in the same transaction and can never go
-- below zero (CHECK). Idempotency keys are globally unique, so a retried request is a no-op.

INSERT INTO platform_settings (key, value) VALUES
    ('wallet.enabled', 'false'),
    ('wallet.commission_percent', '0'),
    ('wallet.topup_min', '5'),
    ('wallet.topup_max', '500')
ON CONFLICT (key) DO NOTHING;

CREATE TABLE booqi_wallets (
    id         BIGSERIAL     PRIMARY KEY,
    public_id  UUID          NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    user_id    BIGINT        NOT NULL UNIQUE REFERENCES users (id) ON DELETE RESTRICT,
    balance    NUMERIC(12,2) NOT NULL DEFAULT 0,
    currency   VARCHAR(3)    NOT NULL DEFAULT 'AZN',
    created_at TIMESTAMP     NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_booqi_wallet_balance CHECK (balance >= 0)
);

CREATE TABLE wallet_transactions (
    id              BIGSERIAL     PRIMARY KEY,
    wallet_id       BIGINT        NOT NULL REFERENCES booqi_wallets (id) ON DELETE RESTRICT,
    type            VARCHAR(16)   NOT NULL,
    amount          NUMERIC(12,2) NOT NULL,          -- signed: credit > 0, debit < 0
    balance_after   NUMERIC(12,2) NOT NULL,
    idempotency_key VARCHAR(160)  NOT NULL UNIQUE,
    business_id     BIGINT,
    sale_id         BIGINT,
    reference       VARCHAR(200),
    reason          VARCHAR(255),
    actor           VARCHAR(255),
    created_at      TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_wallet_txn_type CHECK (type IN ('TOPUP', 'PAYMENT', 'REFUND', 'ADJUSTMENT')),
    CONSTRAINT chk_wallet_txn_amount CHECK (amount <> 0),
    CONSTRAINT chk_wallet_txn_balance CHECK (balance_after >= 0)
);
CREATE INDEX idx_wallet_txn_wallet ON wallet_transactions (wallet_id, id DESC);
CREATE INDEX idx_wallet_txn_sale ON wallet_transactions (sale_id) WHERE sale_id IS NOT NULL;

-- Card top-ups started with a payment provider (Stripe today). Credit lands only when the
-- provider's verified webhook says it was paid.
CREATE TABLE booqi_wallet_topups (
    id           BIGSERIAL     PRIMARY KEY,
    wallet_id    BIGINT        NOT NULL REFERENCES booqi_wallets (id) ON DELETE RESTRICT,
    amount       NUMERIC(12,2) NOT NULL,
    currency     VARCHAR(3)    NOT NULL DEFAULT 'AZN',
    provider     VARCHAR(24)   NOT NULL,
    provider_ref VARCHAR(200),
    status       VARCHAR(12)   NOT NULL DEFAULT 'PENDING',
    created_at   TIMESTAMP     NOT NULL DEFAULT NOW(),
    paid_at      TIMESTAMP,
    CONSTRAINT chk_booqi_topup_amount CHECK (amount > 0),
    CONSTRAINT chk_booqi_topup_status CHECK (status IN ('PENDING', 'PAID', 'FAILED'))
);
CREATE UNIQUE INDEX uq_booqi_topup_provider_ref ON booqi_wallet_topups (provider, provider_ref) WHERE provider_ref IS NOT NULL;

-- Short-lived single-use code the customer shows at the till to authorise a wallet payment.
CREATE TABLE wallet_pay_codes (
    id         BIGSERIAL    PRIMARY KEY,
    wallet_id  BIGINT       NOT NULL REFERENCES booqi_wallets (id) ON DELETE CASCADE,
    code_hash  VARCHAR(64)  NOT NULL,
    expires_at TIMESTAMP    NOT NULL,
    used_at    TIMESTAMP,
    created_at TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_wallet_pay_codes_hash ON wallet_pay_codes (code_hash) WHERE used_at IS NULL;

-- Wrong codes typed at a till, to rate-limit guessing per salon.
CREATE TABLE wallet_code_failures (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT    NOT NULL,
    created_at  TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_wallet_code_failures ON wallet_code_failures (business_id, created_at);

ALTER TABLE sale_payments DROP CONSTRAINT IF EXISTS chk_sale_payment_method;
ALTER TABLE sale_payments ADD CONSTRAINT chk_sale_payment_method CHECK (method IN
    ('CASH','CARD_TERMINAL','CHECK','GIFT_CARD','PACKAGE','MEMBERSHIP','POINTS','VISIT_REWARD','PREPAID','ONLINE','WALLET','BOOQI_WALLET'));
ALTER TABLE sale_refunds DROP CONSTRAINT IF EXISTS chk_sale_refund_method;
ALTER TABLE sale_refunds ADD CONSTRAINT chk_sale_refund_method
    CHECK (method IN ('CASH', 'CARD_TERMINAL', 'CHECK', 'GIFT_CARD', 'ONLINE', 'BOOQI_WALLET'));

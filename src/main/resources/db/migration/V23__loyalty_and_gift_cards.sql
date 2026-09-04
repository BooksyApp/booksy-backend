-- #300 / #301: the growth module — per-business loyalty points and gift cards.

-- ── loyalty ────────────────────────────────────────────────────────────────
CREATE TABLE loyalty_accounts (
    id             BIGSERIAL PRIMARY KEY,
    business_id    BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    client_id      BIGINT NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    points_balance BIGINT NOT NULL DEFAULT 0,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at     TIMESTAMP NOT NULL DEFAULT NOW(),
    UNIQUE (business_id, client_id),
    CONSTRAINT chk_loyalty_balance_non_negative CHECK (points_balance >= 0)
);

CREATE TABLE loyalty_ledger (
    id             BIGSERIAL PRIMARY KEY,
    account_id     BIGINT NOT NULL REFERENCES loyalty_accounts (id) ON DELETE CASCADE,
    delta          BIGINT NOT NULL,
    reason         VARCHAR(40) NOT NULL,
    sale_id        BIGINT,
    appointment_id BIGINT,
    created_at     TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_loyalty_ledger_account ON loyalty_ledger (account_id, created_at DESC);

-- Per-business earn rate: points awarded per whole currency unit spent. NULL = the
-- application default (1 point / unit). Redeem rate is a fixed 100 points = 1.00.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS loyalty_points_per_unit NUMERIC(6, 2);

-- ── gift cards ─────────────────────────────────────────────────────────────
CREATE TABLE gift_cards (
    id              BIGSERIAL PRIMARY KEY,
    business_id     BIGINT NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    code            VARCHAR(32) NOT NULL UNIQUE,
    initial_amount  NUMERIC(10, 2) NOT NULL,
    balance         NUMERIC(10, 2) NOT NULL,
    issued_to_email VARCHAR(255),
    status          VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
    expires_at      TIMESTAMP,
    created_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMP NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_gift_card_status  CHECK (status IN ('ACTIVE', 'REDEEMED', 'VOID', 'EXPIRED')),
    CONSTRAINT chk_gift_card_amounts CHECK (initial_amount > 0 AND balance >= 0 AND balance <= initial_amount)
);
CREATE INDEX idx_gift_cards_business ON gift_cards (business_id);

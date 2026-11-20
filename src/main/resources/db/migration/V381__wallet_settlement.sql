-- What booqi owes each salon for wallet payments. One PAYMENT row per wallet payment, a negative
-- REFUND row (offset) per refund; a manual payout batch flips PENDING rows to PAID.
CREATE TABLE settlement_batches (
    id          BIGSERIAL     PRIMARY KEY,
    business_id BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE RESTRICT,
    total       NUMERIC(12,2) NOT NULL,
    item_count  INTEGER       NOT NULL,
    reference   VARCHAR(200),
    paid_by     VARCHAR(255)  NOT NULL,
    paid_at     TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_settlement_batch_total CHECK (total > 0)
);

CREATE TABLE settlement_items (
    id                 BIGSERIAL     PRIMARY KEY,
    business_id        BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE RESTRICT,
    wallet_txn_id      BIGINT        NOT NULL REFERENCES wallet_transactions (id) ON DELETE RESTRICT,
    sale_id            BIGINT,
    kind               VARCHAR(10)   NOT NULL,              -- PAYMENT | REFUND
    gross_amount       NUMERIC(12,2) NOT NULL,              -- refund rows are negative
    commission_percent NUMERIC(5,2)  NOT NULL DEFAULT 0,
    commission_amount  NUMERIC(12,2) NOT NULL DEFAULT 0,
    net_amount         NUMERIC(12,2) NOT NULL,              -- what the salon is owed
    status             VARCHAR(10)   NOT NULL DEFAULT 'PENDING',
    batch_id           BIGINT        REFERENCES settlement_batches (id),
    created_at         TIMESTAMP     NOT NULL DEFAULT NOW(),
    paid_at            TIMESTAMP,
    CONSTRAINT chk_settlement_kind CHECK (kind IN ('PAYMENT', 'REFUND')),
    CONSTRAINT chk_settlement_status CHECK (status IN ('PENDING', 'PAID', 'VOID')),
    CONSTRAINT uq_settlement_txn UNIQUE (wallet_txn_id)
);
CREATE INDEX idx_settlement_business_status ON settlement_items (business_id, status);
CREATE INDEX idx_settlement_sale ON settlement_items (sale_id) WHERE sale_id IS NOT NULL;

-- FG-W6-07: a client's unpaid rest from a till sale (DEBT) and what they paid back later
-- (SETTLEMENT). The balance is the sum of DEBT minus the sum of SETTLEMENT; no stored total,
-- so a correction is a new row, never an edit.
CREATE TABLE IF NOT EXISTS client_balance_entries (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT         NOT NULL,
    client_id   BIGINT         NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    kind        VARCHAR(12)    NOT NULL,
    amount      NUMERIC(10, 2) NOT NULL,
    sale_id     BIGINT,
    method      VARCHAR(24),
    note        VARCHAR(255),
    created_at  TIMESTAMP      NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_client_balance_kind CHECK (kind IN ('DEBT', 'SETTLEMENT')),
    CONSTRAINT chk_client_balance_amount CHECK (amount > 0)
);

CREATE INDEX IF NOT EXISTS idx_client_balance_client ON client_balance_entries (client_id);

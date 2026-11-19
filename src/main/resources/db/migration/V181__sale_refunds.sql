-- FG-W6-08: a refund of a completed till sale, fully or in part. It is a negative row in
-- sale_payments (reference "REFUND:<refund id>"), so the day's takings net out by method.
-- Only those negative refund rows may be below zero; every tender stays >= 0.
ALTER TABLE sale_payments DROP CONSTRAINT IF EXISTS chk_sale_payment_amount;
ALTER TABLE sale_payments ADD CONSTRAINT chk_sale_payment_amount CHECK (
    amount >= 0 OR (amount < 0 AND reference LIKE 'REFUND:%'));

CREATE TABLE IF NOT EXISTS sale_refunds (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT         NOT NULL,
    sale_id     BIGINT         NOT NULL REFERENCES sales (id) ON DELETE CASCADE,
    amount      NUMERIC(10, 2) NOT NULL,
    method      VARCHAR(24)    NOT NULL,
    reason      VARCHAR(255)   NOT NULL,
    staff_id    BIGINT,
    created_at  TIMESTAMP      NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_sale_refund_amount CHECK (amount > 0),
    CONSTRAINT chk_sale_refund_method CHECK (method IN ('CASH', 'CARD_TERMINAL', 'CHECK'))
);
CREATE INDEX IF NOT EXISTS idx_sale_refunds_sale ON sale_refunds (sale_id);

CREATE TABLE IF NOT EXISTS sale_refund_lines (
    id           BIGSERIAL PRIMARY KEY,
    refund_id    BIGINT         NOT NULL REFERENCES sale_refunds (id) ON DELETE CASCADE,
    sale_item_id BIGINT         NOT NULL REFERENCES sale_items (id) ON DELETE CASCADE,
    quantity     INTEGER        NOT NULL,
    amount       NUMERIC(10, 2) NOT NULL,
    CONSTRAINT chk_sale_refund_line_qty CHECK (quantity > 0)
);
CREATE INDEX IF NOT EXISTS idx_sale_refund_lines_item ON sale_refund_lines (sale_item_id);

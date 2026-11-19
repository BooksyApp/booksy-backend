-- HUB-V3 payments ledger: read one salon's online top-ups by payment time, and a sale's
-- debt rows by sale id, without scanning the whole table.
CREATE INDEX IF NOT EXISTS idx_wallet_topups_business_paid
    ON wallet_topups (business_id, paid_at) WHERE status = 'PAID';
CREATE INDEX IF NOT EXISTS idx_gift_card_orders_business_paid
    ON gift_card_orders (business_id, paid_at) WHERE status = 'PAID';
CREATE INDEX IF NOT EXISTS idx_client_balance_sale
    ON client_balance_entries (sale_id) WHERE sale_id IS NOT NULL;

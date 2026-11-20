-- Online (Stripe) payments go to booqi first; booqi owes the salon the amount minus a commission.
-- They share the wallet's payables ledger: a settlement item now has a source (WALLET | ONLINE).
-- An ONLINE item is keyed by its payment/refund reference instead of a wallet transaction.
ALTER TABLE settlement_items ALTER COLUMN wallet_txn_id DROP NOT NULL;
ALTER TABLE settlement_items ADD COLUMN source VARCHAR(10) NOT NULL DEFAULT 'WALLET';
ALTER TABLE settlement_items ADD COLUMN payment_ref VARCHAR(160);      -- ONLINE: payment key, or the Stripe refund id
ALTER TABLE settlement_items ADD COLUMN payment_intent VARCHAR(120);   -- ONLINE: the Stripe PaymentIntent, links refunds to payments
ALTER TABLE settlement_items ADD CONSTRAINT chk_settlement_source CHECK (source IN ('WALLET', 'ONLINE'));
ALTER TABLE settlement_items ADD CONSTRAINT chk_settlement_ref
    CHECK ((source = 'WALLET' AND wallet_txn_id IS NOT NULL) OR (source = 'ONLINE' AND payment_ref IS NOT NULL));
-- Idempotency: one PAYMENT per payment key, one REFUND per Stripe refund id, however often a webhook replays.
CREATE UNIQUE INDEX uq_settlement_online_ref ON settlement_items (kind, payment_ref) WHERE source = 'ONLINE';
CREATE INDEX idx_settlement_intent ON settlement_items (payment_intent) WHERE payment_intent IS NOT NULL;
CREATE INDEX idx_settlement_created ON settlement_items (created_at);

-- Optional per-salon commission, beating the platform rate. NULL = use the platform rate; 0 is a real agreement.
ALTER TABLE businesses ADD COLUMN commission_percent_override NUMERIC(5,2);
ALTER TABLE businesses ADD CONSTRAINT chk_business_commission_override
    CHECK (commission_percent_override IS NULL OR (commission_percent_override >= 0 AND commission_percent_override <= 100));

-- The platform-wide rate for everything booqi pays out to salons. Seeded from the old wallet-only
-- setting so nothing changes until an admin edits it; wallet.commission_percent stays a fallback.
INSERT INTO platform_settings (key, value)
SELECT 'platform.commission_percent', COALESCE(NULLIF(TRIM((SELECT value FROM platform_settings WHERE key = 'wallet.commission_percent')), ''), '0')
ON CONFLICT (key) DO NOTHING;

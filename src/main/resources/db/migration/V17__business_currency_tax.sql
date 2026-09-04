-- #215: catalog/payment had no currency or tax concept — PaymentService hardcoded "usd".
-- Currency and a default tax rate belong to the business (one jurisdiction per business).
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS currency VARCHAR(3)   NOT NULL DEFAULT 'USD';
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS tax_rate NUMERIC(5,4) NOT NULL DEFAULT 0;  -- 0.0825 = 8.25 %

ALTER TABLE businesses ADD CONSTRAINT chk_businesses_currency
    CHECK (currency ~ '^[A-Z]{3}$') NOT VALID;
ALTER TABLE businesses ADD CONSTRAINT chk_businesses_tax_rate
    CHECK (tax_rate >= 0 AND tax_rate <= 1) NOT VALID;

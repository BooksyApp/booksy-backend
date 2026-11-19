-- FG-W4-03: the salon marks a client VIP on its own clients row. A VIP may book inside the
-- salon's minimum-notice window; the max-days-ahead limit and capacity still apply.
ALTER TABLE clients ADD COLUMN IF NOT EXISTS vip BOOLEAN NOT NULL DEFAULT FALSE;

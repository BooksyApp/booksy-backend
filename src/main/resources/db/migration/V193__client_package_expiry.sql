-- POS v3: a package can expire. NULL = never (every package sold so far). The checkout
-- quote and the till's session consumption skip an expired package.
ALTER TABLE client_packages ADD COLUMN IF NOT EXISTS expires_at TIMESTAMP NULL;

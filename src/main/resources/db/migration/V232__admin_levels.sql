-- Back-office access levels. Every operator keeps users.role = 'ADMIN' (that is what lets them sign in to
-- booqi-admin); this column says how much they may do there. Existing administrators stay FULL.
ALTER TABLE users ADD COLUMN IF NOT EXISTS admin_level VARCHAR(16) NOT NULL DEFAULT 'FULL';
ALTER TABLE users DROP CONSTRAINT IF EXISTS chk_users_admin_level;
ALTER TABLE users ADD CONSTRAINT chk_users_admin_level CHECK (admin_level IN ('FULL', 'OPERATOR', 'SUPPORT'));

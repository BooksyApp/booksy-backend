-- #80 / #88: per-account brute-force lockout with exponential backoff, independent of
-- the spoofable IP-keyed rate limiter. After N consecutive failed logins the account
-- is locked for a cooldown that doubles each further failure (capped); a successful
-- login clears both columns.
ALTER TABLE users ADD COLUMN IF NOT EXISTS failed_login_count INT NOT NULL DEFAULT 0;
ALTER TABLE users ADD COLUMN IF NOT EXISTS locked_until       TIMESTAMP;

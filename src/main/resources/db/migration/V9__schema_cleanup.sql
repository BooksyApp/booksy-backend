-- #118: appointments.timezone was added with a DEFAULT 'UTC' but no code ever reads
-- or writes it. All timestamps are normalised to UTC application-wide (#34,
-- hibernate.jdbc.time_zone + UtcTimeZoneConfig), so a per-row timezone is dead weight.
ALTER TABLE appointments DROP COLUMN IF EXISTS timezone;

-- #122: refresh_tokens.token holds a SHA-256 hex digest (64 chars); the column was
-- declared VARCHAR(512). Tighten it — every stored value is exactly 64 chars, and
-- legacy raw-UUID values (36 chars) also fit.
ALTER TABLE refresh_tokens ALTER COLUMN token TYPE VARCHAR(64);

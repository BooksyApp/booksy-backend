-- Back office "Bu gün": a failed sign-in can now be closed ("Baxdım") instead of only collapsing the panel.
-- handled_at NULL = still open. handled rows stay in the list (dimmed) but never count as real traffic again.
ALTER TABLE login_attempts ADD COLUMN IF NOT EXISTS handled_at   TIMESTAMP    NULL;
ALTER TABLE login_attempts ADD COLUMN IF NOT EXISTS handled_by   VARCHAR(255) NULL;
ALTER TABLE login_attempts ADD COLUMN IF NOT EXISTS handled_note VARCHAR(255) NULL;
CREATE INDEX IF NOT EXISTS idx_login_attempts_open ON login_attempts (created_at) WHERE handled_at IS NULL;

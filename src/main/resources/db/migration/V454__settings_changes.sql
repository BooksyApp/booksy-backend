-- Settings history with the previous value, so the back office can show "old -> new" and revert.
-- Secrets (keys, tokens, passwords) are stored only as a masked hint, never in clear (masked = true).
CREATE TABLE IF NOT EXISTS settings_changes (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    at          TIMESTAMP    NOT NULL DEFAULT now(),
    changed_by  VARCHAR(255) NOT NULL,
    key         VARCHAR(100) NOT NULL,
    old_value   TEXT,
    new_value   TEXT,
    masked      BOOLEAN      NOT NULL DEFAULT FALSE,
    note        VARCHAR(255)
);
CREATE INDEX IF NOT EXISTS idx_settings_changes_at ON settings_changes (at DESC);
CREATE INDEX IF NOT EXISTS idx_settings_changes_key ON settings_changes (key, at DESC);

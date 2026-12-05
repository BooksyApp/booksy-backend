-- Back office: who tries to sign in and why it fails (2026-12-05).
-- login_attempts: one row per FAILED sign-in. The e-mail is stored in full so the founder can tell a
-- test address from a real person. The IP is never stored: origin is only a label (GOOGLE / APPLE /
-- OTHER) worked out from the IP at write time. Rows older than 30 days are purged by a scheduled job.
CREATE TABLE IF NOT EXISTS login_attempts (
    id          BIGSERIAL PRIMARY KEY,
    created_at  TIMESTAMP    NOT NULL DEFAULT now(),
    email       VARCHAR(255),
    reason      VARCHAR(24)  NOT NULL,
    app         VARCHAR(16),
    app_version VARCHAR(32),
    user_agent  VARCHAR(200),
    origin      VARCHAR(8),
    user_id     BIGINT
);
CREATE INDEX IF NOT EXISTS idx_login_attempts_created ON login_attempts (created_at);

-- Same label on anonymous funnel events. Old rows stay NULL ("unknown"): not guessed.
ALTER TABLE funnel_events ADD COLUMN IF NOT EXISTS origin VARCHAR(8);

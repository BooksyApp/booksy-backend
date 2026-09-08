-- What an administrator did, and when.
--
-- The back office can suspend a salon, block a customer and change what country a
-- business bills in. Those are decisions someone will ask about later — "who turned this
-- off" has to have an answer, and the alternative is reading application logs that roll
-- over in a fortnight.
CREATE TABLE IF NOT EXISTS admin_audit (
    id          BIGSERIAL PRIMARY KEY,
    actor_email VARCHAR(255) NOT NULL,
    action      VARCHAR(64)  NOT NULL,
    -- What it was done to: "business" 42, "user" 7, "country" PL.
    target_type VARCHAR(32),
    target_id   VARCHAR(64),
    detail      VARCHAR(500),
    created_at  TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_admin_audit_created ON admin_audit (created_at DESC);
CREATE INDEX IF NOT EXISTS idx_admin_audit_target ON admin_audit (target_type, target_id);

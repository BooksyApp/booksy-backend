-- #75 / #77: access-token denylist. A stolen bearer token was usable for its full 24h
-- lifetime with no kill switch. Logout (and "log out everywhere") now records the
-- token's jti here; EdgeAuthenticationFilter / JwtAuthFilter reject any request whose
-- jti is listed. Rows are purged once past expires_at.
CREATE TABLE revoked_access_tokens (
    jti        VARCHAR(64) PRIMARY KEY,
    user_id    BIGINT,
    expires_at TIMESTAMP NOT NULL,
    revoked_at TIMESTAMP NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_revoked_access_tokens_expires ON revoked_access_tokens (expires_at);

-- #76: refresh-token reuse detection. Rotation used to hard-delete the old token, so a
-- replayed (already-rotated) token just 404'd and the theft went unnoticed. Keep the
-- rotated token, marked used_at; presenting a used token is treated as compromise and
-- the whole family is revoked.
ALTER TABLE refresh_tokens ADD COLUMN IF NOT EXISTS used_at TIMESTAMP;

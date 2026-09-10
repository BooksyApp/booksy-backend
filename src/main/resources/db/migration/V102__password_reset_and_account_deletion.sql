-- Password reset, and deleting an account from inside the app.
--
-- Both were missing entirely. A customer who forgot their password had no route back to
-- their own account, and Apple refuses an app that creates accounts without offering to
-- delete them — so neither is a feature request, they are the two things standing between
-- this app and the store.

-- One row per reset request. The token itself is never stored: only its SHA-256, so a
-- copy of this table is not a set of working reset links.
CREATE TABLE IF NOT EXISTS password_reset_tokens (
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    expires_at  TIMESTAMP   NOT NULL,
    used_at     TIMESTAMP,
    created_at  TIMESTAMP   NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_password_reset_user ON password_reset_tokens (user_id);
CREATE INDEX IF NOT EXISTS idx_password_reset_expires ON password_reset_tokens (expires_at);

-- Deleting an account closes it; it does not erase the salon's books.
--
-- A past appointment is the salon's record of work it did and money it took, and it has to
-- survive. So the row stays, the person is unlinked from it: the identifying columns are
-- overwritten and `deleted_at` is set, which is what every later query treats as "gone".
ALTER TABLE users ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMP;

-- Partial, because the only rows anybody looks up by this are the deleted ones.
CREATE INDEX IF NOT EXISTS idx_users_deleted_at ON users (deleted_at) WHERE deleted_at IS NOT NULL;

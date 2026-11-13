-- A team member can have their own sign-in. "ADD AND SEND INVITE" used to create a client
-- referral invitation that nobody received and that could not be turned into an account.

-- Team members sign in with their own role; the salon-side role (OWNER/MANAGER/STAFF)
-- lives on the staff row.
ALTER TABLE users DROP CONSTRAINT IF EXISTS chk_users_role;
ALTER TABLE users ADD CONSTRAINT chk_users_role
    CHECK (role IN ('CUSTOMER', 'BUSINESS_OWNER', 'ADMIN', 'STAFF')) NOT VALID;

ALTER TABLE staff ADD COLUMN IF NOT EXISTS user_id BIGINT REFERENCES users (id) ON DELETE SET NULL;

-- One person is one team member per salon.
CREATE UNIQUE INDEX IF NOT EXISTS uq_staff_business_user
    ON staff (business_id, user_id) WHERE user_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_staff_user ON staff (user_id) WHERE user_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS staff_invites (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    staff_id    BIGINT       NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    email       VARCHAR(255) NOT NULL,
    -- Only the hash is kept: a copy of this table is not a set of working links.
    token_hash  VARCHAR(64)  NOT NULL UNIQUE,
    expires_at  TIMESTAMP    NOT NULL,
    accepted_at TIMESTAMP,
    revoked_at  TIMESTAMP,
    created_at  TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_staff_invites_staff ON staff_invites (staff_id);

-- Assisted onboarding: booqi's team creates a salon FOR an owner (services, hours, a public page) and the
-- owner claims it by setting a password from an emailed single-use link. One row per assisted salon.
-- The link's token is the existing password_reset_tokens row (hashed, single use); only its hash is kept here
-- so a resend can retire the old one. A claim is any password set for the owner account.
CREATE TABLE IF NOT EXISTS assisted_salons (
    id                 BIGSERIAL PRIMARY KEY,
    business_id        BIGINT       NOT NULL UNIQUE REFERENCES businesses (id) ON DELETE CASCADE,
    owner_user_id      BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    owner_email        VARCHAR(255) NOT NULL,
    owner_name         VARCHAR(255),
    service_template   VARCHAR(40),
    created_by_user_id BIGINT,
    created_by_email   VARCHAR(255),
    token_hash         VARCHAR(64),
    token_expires_at   TIMESTAMP,
    invite_sent_at     TIMESTAMP,
    invite_count       INTEGER      NOT NULL DEFAULT 0,
    invite_queued      BOOLEAN      NOT NULL DEFAULT FALSE,
    claimed_at         TIMESTAMP,
    revoked_at         TIMESTAMP,
    revoked_by_email   VARCHAR(255),
    created_at         TIMESTAMP    NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS ux_assisted_salons_owner ON assisted_salons (owner_user_id);
CREATE INDEX IF NOT EXISTS idx_assisted_salons_created ON assisted_salons (created_by_user_id, created_at);

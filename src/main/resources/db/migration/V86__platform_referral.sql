-- The referral programme was salon-scoped: referral_codes.business_id is NOT NULL, and a
-- customer only got a code once they had a client record at a salon AND that salon had
-- created a UNIVERSAL template. So a new customer opening the Referral screen saw nothing
-- and was told to book first — a feature whose whole premise is "invite a friend before
-- you have one" was unreachable until after the thing it was meant to cause.
--
-- Referring someone to booqi is a platform act, not a salon's. Every account gets a code,
-- customers and salon owners alike.

ALTER TABLE users ADD COLUMN IF NOT EXISTS referral_code VARCHAR(16);

-- Deterministic from the id, so the backfill cannot collide: multiplying by an odd
-- constant modulo 2^32 is a bijection, which a random backfill over an existing table
-- could not promise without a retry loop.
UPDATE users
   SET referral_code = 'BQ' || UPPER(LPAD(TO_HEX((id * 2654435761) % 4294967296), 8, '0'))
 WHERE referral_code IS NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_users_referral_code ON users (UPPER(referral_code));

CREATE TABLE IF NOT EXISTS platform_referrals (
    id                BIGSERIAL PRIMARY KEY,
    referrer_user_id  BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    -- One person is referred once, by one person. Without this a code could be re-entered
    -- to pay a second referrer for the same signup.
    referred_user_id  BIGINT       NOT NULL UNIQUE REFERENCES users (id) ON DELETE CASCADE,
    code              VARCHAR(16)  NOT NULL,
    status            VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    -- Where the qualifying visit happened, and what the referrer was paid there.
    business_id       BIGINT,
    reward_points     INTEGER      NOT NULL DEFAULT 0,
    created_at        TIMESTAMP    NOT NULL DEFAULT now(),
    qualified_at      TIMESTAMP,

    CONSTRAINT chk_platform_referral_status CHECK (status IN ('PENDING','QUALIFIED','CANCELLED')),
    CONSTRAINT chk_platform_referral_not_self CHECK (referrer_user_id <> referred_user_id)
);

CREATE INDEX IF NOT EXISTS idx_platform_referrals_referrer
    ON platform_referrals (referrer_user_id, status);

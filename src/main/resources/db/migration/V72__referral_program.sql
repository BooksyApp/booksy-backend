-- salon-hub #32: the Referral Program page called nine endpoints that did not exist —
-- there was no ReferralController, no service, no tables. This is the schema behind it.
--
-- Two reward shapes on purpose, because the two referrer kinds are paid differently:
--   CLIENT_REFERRAL   a client invites a client   -> loyalty points on the referrer's balance
--   BUSINESS_REFERRAL a salon invites a salon     -> a tier (free month, featured placement)
-- A reward is never granted on signup alone. It is granted once the referred client has
-- actually completed a visit and paid at least `min_payment_amount`, within
-- `qualify_window_days` of the code being used — otherwise the programme pays for
-- registrations that never become customers.

CREATE TABLE IF NOT EXISTS referral_codes (
    id                  BIGSERIAL PRIMARY KEY,
    business_id         BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    owner_id            BIGINT       NOT NULL,          -- client id, or business id for BUSINESS_REFERRAL
    code                VARCHAR(40)  NOT NULL,
    type                VARCHAR(20)  NOT NULL,          -- CLIENT_REFERRAL | BUSINESS_REFERRAL | UNIVERSAL
    status              VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    description         VARCHAR(500),

    -- What the referrer gets (CLIENT_REFERRAL).
    reward_amount       NUMERIC(10,2) NOT NULL DEFAULT 0,
    reward_points       INTEGER       NOT NULL DEFAULT 0,
    -- What the invited person gets.
    new_user_reward     NUMERIC(10,2) NOT NULL DEFAULT 0,
    new_user_points     INTEGER       NOT NULL DEFAULT 0,

    -- What the referrer gets (BUSINESS_REFERRAL). NULL for client referrals.
    reward_tier         VARCHAR(40),                    -- FREE_MONTH | FEATURED_30D

    -- Qualification rules. A reward is owed only when both are satisfied.
    min_payment_amount  NUMERIC(10,2) NOT NULL DEFAULT 0,
    qualify_window_days INTEGER       NOT NULL DEFAULT 90,

    max_uses            INTEGER,                        -- NULL = unlimited
    current_uses        INTEGER      NOT NULL DEFAULT 0,
    expires_at          TIMESTAMP,
    created_at          TIMESTAMP    NOT NULL DEFAULT now(),
    updated_at          TIMESTAMP    NOT NULL DEFAULT now(),

    CONSTRAINT chk_referral_type   CHECK (type IN ('CLIENT_REFERRAL','BUSINESS_REFERRAL','UNIVERSAL')),
    CONSTRAINT chk_referral_status CHECK (status IN ('ACTIVE','INACTIVE','EXPIRED','SUSPENDED'))
);

-- One code string per business. Codes are handed out to people; a duplicate would make
-- attribution ambiguous and the reward unassignable.
CREATE UNIQUE INDEX IF NOT EXISTS uq_referral_codes_business_code
    ON referral_codes (business_id, UPPER(code));
CREATE INDEX IF NOT EXISTS idx_referral_codes_owner ON referral_codes (business_id, owner_id);

CREATE TABLE IF NOT EXISTS referral_usages (
    id                   BIGSERIAL PRIMARY KEY,
    referral_code_id     BIGINT       NOT NULL REFERENCES referral_codes (id) ON DELETE CASCADE,
    business_id          BIGINT       NOT NULL,
    used_by_user_id      BIGINT       NOT NULL,
    referred_client_id   BIGINT,
    referred_business_id BIGINT,
    -- PENDING until the referred client qualifies; REWARDED once paid out.
    status               VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    reward_amount        NUMERIC(10,2),
    reward_points        INTEGER,
    new_user_reward      NUMERIC(10,2),
    new_user_points      INTEGER,
    notes                VARCHAR(500),
    used_at              TIMESTAMP    NOT NULL DEFAULT now(),
    rewarded_at          TIMESTAMP,

    CONSTRAINT chk_referral_usage_status CHECK (status IN ('PENDING','REWARDED','FAILED','CANCELLED'))
);

-- The same person must not be counted twice for one code.
CREATE UNIQUE INDEX IF NOT EXISTS uq_referral_usage_once
    ON referral_usages (referral_code_id, used_by_user_id);
CREATE INDEX IF NOT EXISTS idx_referral_usages_business ON referral_usages (business_id, status);

-- The FEATURED_30D tier needs somewhere to record the promotion.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS featured_until TIMESTAMP;
CREATE INDEX IF NOT EXISTS idx_businesses_featured ON businesses (featured_until)
    WHERE featured_until IS NOT NULL;

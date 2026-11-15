-- Proof of consent. The law puts the burden of proving consent on whoever collects it, so
-- every acceptance and every marketing opt-in/out is written down: who, what, which wording
-- (version), when, from where, and the network details the request already carries.
CREATE TABLE IF NOT EXISTS consent_log (
    id            BIGSERIAL PRIMARY KEY,
    user_id       BIGINT,
    email         VARCHAR(255),
    business_id   BIGINT,
    -- terms, privacy, marketing_email, marketing_sms, salon_terms, owner_tips
    consent_type  VARCHAR(40)  NOT NULL,
    granted       BOOLEAN      NOT NULL,
    text_version  VARCHAR(40),
    -- web_signup, web_profile, hub_register, hub_staff, app, ...
    source        VARCHAR(40),
    ip            VARCHAR(64),
    user_agent    VARCHAR(255),
    created_at    TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_consent_log_email ON consent_log (LOWER(email), created_at DESC);
CREATE INDEX IF NOT EXISTS idx_consent_log_user ON consent_log (user_id);

-- The latest terms a user accepted, readable without scanning the log.
ALTER TABLE users ADD COLUMN IF NOT EXISTS terms_accepted_at TIMESTAMP;
ALTER TABLE users ADD COLUMN IF NOT EXISTS terms_version VARCHAR(40);

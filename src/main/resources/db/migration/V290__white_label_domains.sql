-- White-label booking page on a salon's own domain (book.mysalon.az). One domain per salon; the
-- domain is served only after its DNS points at booqi (status VERIFIED) and only while the salon's
-- plan has the white_label feature flag.
CREATE TABLE IF NOT EXISTS business_domains (
    id              BIGSERIAL    PRIMARY KEY,
    business_id     BIGINT       NOT NULL UNIQUE REFERENCES businesses (id) ON DELETE CASCADE,
    domain          VARCHAR(253) NOT NULL,
    status          VARCHAR(12)  NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'VERIFIED', 'FAILED')),
    verified_at     TIMESTAMPTZ,
    last_checked_at TIMESTAMPTZ,
    last_error      VARCHAR(300),
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_business_domains_domain ON business_domains (LOWER(domain));

-- Paid-plan feature: off for everyone until ops (or the plan) turns it on for a salon.
INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled, description) VALUES
    ('white_label', 'global', '*', false, 'Own domain + white-label booking page (paid plan)')
ON CONFLICT (flag_key, scope_type, scope_id) DO NOTHING;

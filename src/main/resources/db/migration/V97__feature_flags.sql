-- platform_settings is one global value per key, which is the wrong shape for the thing
-- it kept being used for: turning a feature on for one country, or for one salon, before
-- turning it on for everyone. Doing that with global keys means either shipping to all
-- 248 salons at once or not shipping at all.
--
-- A flag resolves most-specific-first: this business, then its country, then the global
-- default, then off. Three rows, one answer, no code change to widen a rollout.

CREATE TABLE IF NOT EXISTS feature_flags (
    id          BIGSERIAL    PRIMARY KEY,
    flag_key    VARCHAR(80)  NOT NULL,
    -- 'global' | 'country' | 'business'. scope_id is the country code or the business id;
    -- NULL for global, which is why it cannot be part of the unique key directly.
    scope_type  VARCHAR(16)  NOT NULL,
    scope_id    VARCHAR(64)  NOT NULL DEFAULT '*',
    enabled     BOOLEAN      NOT NULL DEFAULT false,
    -- What this flag is for, in the words of whoever added it. A flag nobody can explain
    -- is a flag nobody dares delete.
    description VARCHAR(255),
    updated_by  VARCHAR(255),
    updated_at  TIMESTAMP    NOT NULL DEFAULT now(),

    CONSTRAINT chk_feature_flag_scope CHECK (scope_type IN ('global', 'country', 'business')),
    CONSTRAINT uq_feature_flag UNIQUE (flag_key, scope_type, scope_id)
);

CREATE INDEX IF NOT EXISTS idx_feature_flags_key ON feature_flags (flag_key);

-- The flags that exist today, all off, so the back office lists something meaningful on
-- its first load rather than an empty page with a "new flag" button.
INSERT INTO feature_flags (flag_key, scope_type, scope_id, enabled, description) VALUES
    ('memberships',      'global', '*', false, 'Membership plans in the app and the till'),
    ('packages',         'global', '*', false, 'Prepaid service packages'),
    ('recurring',        'global', '*', false, 'Repeating appointments'),
    ('group_booking',    'global', '*', false, 'Booking for more than one person'),
    ('loyalty_cards',    'global', '*', true,  'Stamp cards'),
    ('gift_cards',       'global', '*', true,  'Gift cards'),
    ('platform_referral','global', '*', true,  'Refer a friend, platform-wide'),
    ('waitlist',         'global', '*', true,  'Join the waitlist when a salon is full')
ON CONFLICT (flag_key, scope_type, scope_id) DO NOTHING;

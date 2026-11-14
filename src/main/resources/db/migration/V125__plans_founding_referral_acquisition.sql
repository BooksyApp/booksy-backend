-- Pricing launch: plans (Start / Pro / Studio) with per-country prices, feature gating,
-- the founding-salon offer, salon-to-salon referral, how a salon found booqi, and a
-- per-country floor for promotion budgets. See business/pricing.md and decisions.md.
--
-- Everything the COO may want to change is DATA here, not code: prices, which plan unlocks
-- which feature, staff caps, the founding cap.

-- ---------------------------------------------------------------- plans
CREATE TABLE subscription_plans (
    plan_key   VARCHAR(40)  PRIMARY KEY,
    name       VARCHAR(80)  NOT NULL,
    plan_rank  INT          NOT NULL UNIQUE,      -- higher includes everything below it
    max_staff  INT          NOT NULL,
    active     BOOLEAN      NOT NULL DEFAULT true,
    created_at TIMESTAMP    NOT NULL DEFAULT now()
);

INSERT INTO subscription_plans (plan_key, name, plan_rank, max_staff) VALUES
    ('start',  'Start',  0, 1),
    ('pro',    'Pro',    1, 3),
    ('studio', 'Studio', 2, 10);

-- Monthly price in the country's own currency. A country with no row for a plan has no
-- public price for it yet (the hub then says "contact us" instead of inventing a number).
CREATE TABLE plan_prices (
    plan_key      VARCHAR(40)   NOT NULL REFERENCES subscription_plans (plan_key),
    country_code  VARCHAR(2)    NOT NULL REFERENCES supported_countries (code),
    monthly_price NUMERIC(10,2) NOT NULL CHECK (monthly_price >= 0),
    currency      VARCHAR(3)    NOT NULL,
    PRIMARY KEY (plan_key, country_code)
);

INSERT INTO plan_prices (plan_key, country_code, monthly_price, currency) VALUES
    ('start',  'PL',   0, 'PLN'), ('pro',  'PL',  89, 'PLN'), ('studio', 'PL', 169, 'PLN'),
    ('start',  'AZ',   0, 'AZN'), ('pro',  'AZ',  29, 'AZN'), ('studio', 'AZ',  59, 'AZN');

-- Which plan unlocks which gated feature. The server filter and the hub both read this.
CREATE TABLE plan_features (
    feature_key VARCHAR(40)  PRIMARY KEY,
    min_plan    VARCHAR(40)  NOT NULL REFERENCES subscription_plans (plan_key),
    label       VARCHAR(120) NOT NULL,
    sort_order  INT          NOT NULL DEFAULT 100
);

INSERT INTO plan_features (feature_key, min_plan, label, sort_order) VALUES
    ('campaigns',  'pro',    'Marketing campaigns and promo codes', 10),
    ('loyalty',    'pro',    'Loyalty programme',                   20),
    ('gift_cards', 'pro',    'Gift cards',                          30),
    ('deposits',   'pro',    'Deposits and no-show protection',     40),
    ('pos',        'pro',    'Cash drawer',                         50),
    ('roles',      'studio', 'Roles and permissions',               60);

-- Time-boxed entitlements, any source: LEGACY (salons that existed at launch), FOUNDING,
-- REFERRAL (a free month earned), ADMIN. The effective plan is the highest of the paid
-- subscription and every grant that is live right now.
CREATE TABLE business_plan_grants (
    id          BIGSERIAL    PRIMARY KEY,
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    plan_key    VARCHAR(40)  NOT NULL REFERENCES subscription_plans (plan_key),
    source      VARCHAR(20)  NOT NULL CHECK (source IN ('LEGACY', 'FOUNDING', 'REFERRAL', 'ADMIN')),
    starts_at   TIMESTAMP    NOT NULL DEFAULT now(),
    ends_at     TIMESTAMP,                       -- NULL = no end
    max_staff   INT,                             -- overrides the plan's cap when set
    note        VARCHAR(255),
    revoked_at  TIMESTAMP,
    created_by  VARCHAR(255),
    created_at  TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX idx_plan_grants_business ON business_plan_grants (business_id);

-- NO SALON LOSES ACCESS AT LAUNCH: every salon that exists now keeps Pro, with no end date
-- and no staff cap below what it can already have. An admin can revoke a grant by hand.
INSERT INTO business_plan_grants (business_id, plan_key, source, ends_at, max_staff, note, created_by)
SELECT id, 'pro', 'LEGACY', NULL, 10, 'Existing salon at pricing launch', 'migration V125'
FROM businesses;

-- ---------------------------------------------------------------- founding offer
CREATE TABLE founding_memberships (
    id               BIGSERIAL    PRIMARY KEY,
    business_id      BIGINT       NOT NULL UNIQUE REFERENCES businesses (id) ON DELETE CASCADE,
    country_code     VARCHAR(2)   NOT NULL REFERENCES supported_countries (code),
    seat_no          INT          NOT NULL,       -- 1..cap within the country
    started_at       TIMESTAMP    NOT NULL DEFAULT now(),
    free_until       TIMESTAMP    NOT NULL,       -- Pro free until here (6 months)
    discount_until   TIMESTAMP    NOT NULL,       -- then discount_percent off until here (12 months)
    discount_percent INT          NOT NULL DEFAULT 50,
    status           VARCHAR(12)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    grant_id         BIGINT       REFERENCES business_plan_grants (id),
    note             VARCHAR(255),
    created_at       TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT uq_founding_seat UNIQUE (country_code, seat_no)
);

INSERT INTO platform_settings (key, value) VALUES ('founding.max_per_country', '100')
ON CONFLICT (key) DO NOTHING;

-- ---------------------------------------------------------------- acquisition source
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS acquisition_source VARCHAR(20)
    CHECK (acquisition_source IN ('referral', 'instagram', 'sales', 'search', 'other'));
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS acquisition_detail VARCHAR(255);
CREATE INDEX IF NOT EXISTS idx_businesses_acquisition ON businesses (acquisition_source);

-- ---------------------------------------------------------------- salon -> salon referral
CREATE TABLE salon_referrals (
    id                   BIGSERIAL   PRIMARY KEY,
    referrer_business_id BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    referred_business_id BIGINT      NOT NULL UNIQUE REFERENCES businesses (id) ON DELETE CASCADE,
    code                 VARCHAR(40) NOT NULL,
    status               VARCHAR(12) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'REWARDED')),
    bookings_required    INT         NOT NULL DEFAULT 10,
    created_at           TIMESTAMP   NOT NULL DEFAULT now(),
    rewarded_at          TIMESTAMP,
    referrer_grant_id    BIGINT      REFERENCES business_plan_grants (id),
    referred_grant_id    BIGINT      REFERENCES business_plan_grants (id),
    CONSTRAINT chk_salon_referral_self CHECK (referrer_business_id <> referred_business_id)
);
CREATE INDEX idx_salon_referrals_referrer ON salon_referrals (referrer_business_id);

-- ---------------------------------------------------------------- promotions floor per country
-- promotions.min_daily stays the fallback for a country with no row of its own.
INSERT INTO platform_settings (key, value) VALUES
    ('promotions.min_daily.PL', '10'),
    ('promotions.min_daily.AZ', '3')
ON CONFLICT (key) DO NOTHING;

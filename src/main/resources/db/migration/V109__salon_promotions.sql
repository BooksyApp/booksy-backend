-- Salons paying to be seen.
--
-- `businesses.featured_until` has existed since V72 and does three quarters of the job: a
-- promoted salon already sorts first in the public list and already shows a "Promoted"
-- badge in the app. What it cannot do is be a product. It is a timestamp an administrator
-- sets by hand — no salon can buy it, no money is attached to it, and nothing records what
-- the salon got for it.
--
-- These tables are the missing quarter: what was sold, to whom, for how much, and what it
-- delivered.

-- ---------------------------------------------------------------------------
-- What was sold.
--
-- One row per purchase, not per salon: a salon that promotes itself in March and again in
-- June has two, and the March one stays as the record of what March cost and returned.
-- businesses.featured_until is still the fast path every read uses; this is the ledger
-- behind it, and PromotionService keeps the column in step.
CREATE TABLE IF NOT EXISTS salon_promotions (
    id              BIGSERIAL PRIMARY KEY,
    business_id     BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    -- Where it runs. A salon in Warsaw must not be advertised to somebody in Baku, and
    -- scoping by country is also what divides the inventory into sellable slots.
    country_code    VARCHAR(2)  REFERENCES supported_countries (code),
    starts_at       TIMESTAMP   NOT NULL,
    ends_at         TIMESTAMP   NOT NULL,
    -- What was actually charged, in the currency that was charged. Stored rather than
    -- derived: the price is a platform setting that will change, and a promotion sold at
    -- last month's price must not be re-priced by a later edit.
    amount          NUMERIC(10,2) NOT NULL DEFAULT 0,
    currency        VARCHAR(3),
    stripe_payment_intent VARCHAR(255),
    -- PENDING until the money lands, ACTIVE while it runs, ENDED afterwards, CANCELLED if
    -- it was refunded. A promotion only ever displays while it is ACTIVE, so a failed card
    -- cannot buy placement.
    status          VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    created_at      TIMESTAMP   NOT NULL DEFAULT now(),
    created_by      VARCHAR(255),
    CONSTRAINT chk_salon_promotions_window CHECK (ends_at > starts_at),
    CONSTRAINT chk_salon_promotions_status
        CHECK (status IN ('PENDING', 'ACTIVE', 'ENDED', 'CANCELLED'))
);

-- The one query the booking surfaces run: who is promoted here, right now.
CREATE INDEX IF NOT EXISTS idx_salon_promotions_live
    ON salon_promotions (country_code, starts_at, ends_at) WHERE status = 'ACTIVE';
CREATE INDEX IF NOT EXISTS idx_salon_promotions_business
    ON salon_promotions (business_id, created_at DESC);

-- ---------------------------------------------------------------------------
-- What it delivered.
--
-- Daily aggregates, deliberately — not a row per impression. A single busy country would
-- write millions of rows a month to answer a question whose useful granularity is "how
-- many yesterday", and the salon's chart is drawn from days either way.
--
-- surface names where it was seen ('home', 'list', 'search'), because "my ad got 4000
-- impressions" is not actionable and "3200 of them were on the home page" is.
CREATE TABLE IF NOT EXISTS promotion_stats (
    promotion_id BIGINT  NOT NULL REFERENCES salon_promotions (id) ON DELETE CASCADE,
    on_date      DATE    NOT NULL,
    surface      VARCHAR(20) NOT NULL,
    impressions  BIGINT  NOT NULL DEFAULT 0,
    clicks       BIGINT  NOT NULL DEFAULT 0,
    PRIMARY KEY (promotion_id, on_date, surface)
);

CREATE INDEX IF NOT EXISTS idx_promotion_stats_date ON promotion_stats (on_date);

-- ---------------------------------------------------------------------------
-- What it costs and how much of it exists.
--
-- Both are platform settings rather than columns because they are the platform's pricing,
-- not a salon's, and they have to be changeable from the back office by the people who set
-- prices — the same reason the Stripe keys moved there in V107.
--
-- On slots: selling an unlimited number of "top of the list" placements makes each one
-- worth nothing, and the salon that paid first is the one that notices. The cap is what
-- makes the price mean something; when it is reached the next salon is told the period is
-- sold out rather than sold a placement it will not get.
--
-- On max_per_list: how many promoted salons may appear in one list. Set to 5 on request.
-- Worth knowing what that buys: with five shown inside the first five positions, the first
-- unpromoted salon is the sixth result — the whole of the first screen is advertising.
-- It is a setting precisely so that can be tried and turned down without a release.
INSERT INTO platform_settings (key, value) VALUES
    ('promotions.enabled',        'false'),
    ('promotions.price',          '0'),
    ('promotions.period_days',    '7'),
    -- Per country, per running period.
    ('promotions.slots',          '5'),
    ('promotions.max_per_list',   '5')
ON CONFLICT (key) DO NOTHING;

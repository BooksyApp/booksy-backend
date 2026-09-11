-- Promotions repriced: a daily budget, not a fixed package.
--
-- V109 sold a fixed period at a fixed price, with a slot count per country to stop the
-- placement being diluted. Two things were wrong with that shape:
--
--   * "Pay more, get more" was not true. A flat fee buys a place in a queue, and doubling
--     it buys the same place.
--   * It had to refuse people. With a slot count, the sixth salon that wants promotion is
--     turned away — and a marketplace whose answer is "no" has a smaller ceiling than one
--     whose answer is "here is what that will buy you today".
--
-- A daily budget fixes both. Delivery is shared in proportion to the rate, so twice the
-- budget really is about twice the impressions; nobody is refused, because there is no
-- inventory to run out of; and what a rate actually buys is answered by a forecast made
-- from what money bought here yesterday, before the salon commits.
--
-- This is a separate migration rather than an edit to V109 because V109 has already run.
-- Changing an applied migration changes its checksum, and Flyway then refuses to start —
-- which is exactly how this file came to exist.

-- ---------------------------------------------------------------------------
-- The rate, and the window it runs for.
--
-- Both nullable at first so the backfill below can fill them for anything V109 sold, then
-- made NOT NULL. `amount` stays as what was actually charged: the total is what went on
-- the card, and a later change to the rate must not rewrite history.
ALTER TABLE salon_promotions ADD COLUMN IF NOT EXISTS daily_budget NUMERIC(10,2);
ALTER TABLE salon_promotions ADD COLUMN IF NOT EXISTS days         INTEGER;

-- Anything sold under the old model: spread its total evenly across the days it ran, which
-- is the honest reading of a flat fee for a fixed window.
UPDATE salon_promotions
SET days = GREATEST(1, CEIL(EXTRACT(EPOCH FROM (ends_at - starts_at)) / 86400)::int)
WHERE days IS NULL;

UPDATE salon_promotions
SET daily_budget = GREATEST(ROUND(COALESCE(amount, 0) / NULLIF(days, 0), 2), 0.01)
WHERE daily_budget IS NULL;

ALTER TABLE salon_promotions ALTER COLUMN daily_budget SET NOT NULL;
ALTER TABLE salon_promotions ALTER COLUMN days         SET NOT NULL;

ALTER TABLE salon_promotions DROP CONSTRAINT IF EXISTS chk_salon_promotions_budget;
ALTER TABLE salon_promotions ADD CONSTRAINT chk_salon_promotions_budget
    CHECK (daily_budget > 0 AND days > 0);

-- ---------------------------------------------------------------------------
-- The rules of the marketplace, repriced.
--
-- min_daily is a floor, so the marketplace cannot fill with rates too small to serve — a
-- hundred salons at a penny a day is a hundred salons that each get nothing and all feel
-- cheated. max_days caps how far ahead a salon can commit.
--
-- max_per_list is carried over untouched: how many promoted salons may appear in one list.
INSERT INTO platform_settings (key, value) VALUES
    ('promotions.min_daily', '5'),
    ('promotions.max_days',  '90')
ON CONFLICT (key) DO NOTHING;

-- The package settings have no reader left. Deleted rather than left behind, because a
-- stale price sitting in the settings table is a price somebody eventually reads and
-- charges.
DELETE FROM platform_settings
WHERE key IN ('promotions.price', 'promotions.period_days', 'promotions.slots');

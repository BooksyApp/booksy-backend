-- Taking money for a booking, and splitting it.
--
-- SavedCardService already saves a card off-session and charges it (SetupIntent ->
-- PaymentIntent with off_session + confirm). What it cannot do is get any of that money
-- to the salon: the charge lands wholly on the platform account and stops there. That is
-- the gap this migration fills.
--
-- Two halves:
--   1. Where the money goes  -> businesses.stripe_account_id (Stripe Connect).
--   2. What the platform keeps -> supported_countries.platform_fee_*.

-- ---------------------------------------------------------------------------
-- 1. The salon's Stripe account.
--
-- A salon is paid through a Connect account it owns; the platform never holds its money
-- beyond the transfer. Onboarding is Stripe-hosted, so all we store is the id it hands
-- back plus the two capability flags Stripe reports afterwards.
--
-- charges_enabled/payouts_enabled are cached rather than derived because deciding
-- whether to route a payment cannot wait on a Stripe round-trip in the booking path.
-- They are refreshed from the account.updated webhook.
ALTER TABLE businesses
    ADD COLUMN IF NOT EXISTS stripe_account_id      VARCHAR(64),
    ADD COLUMN IF NOT EXISTS stripe_charges_enabled BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS stripe_payouts_enabled BOOLEAN NOT NULL DEFAULT false,
    ADD COLUMN IF NOT EXISTS stripe_onboarded_at    TIMESTAMP;

-- One Connect account belongs to exactly one salon. A duplicate here would send two
-- salons' takings to the same bank account, which is the one payment bug with no clean
-- recovery. Partial, because the column is NULL for every salon not yet onboarded.
CREATE UNIQUE INDEX IF NOT EXISTS uq_businesses_stripe_account
    ON businesses (stripe_account_id) WHERE stripe_account_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- 2. The platform's cut, per country.
--
-- Deliberately NOT called "commission": payment/CommissionService already owns that word
-- for what a staff member earns from a sale (commission_rules, commissions). This is a
-- different party taking a different cut, and one table reading like the other is how
-- somebody eventually pays a stylist the platform's fee.
--
-- This rate is ALL-IN: booqi's own margin plus what Stripe charges, quoted to the salon
-- as one number. The salon is told "12%" and receives exactly 88% of every booking; it
-- never sees a card fee, and it never has to be told why this month's deduction differs
-- from last month's because a customer paid with a non-EU card. The platform absorbs
-- that variance, which is the whole point of quoting one rate -- so when Stripe's
-- pricing moves, platform_fee_percent is what gets re-priced, per country, right here.
--
-- Percent AND fixed because card fees are quoted that way everywhere ("2% + 1 zl") and
-- an all-in rate has to be able to absorb a fixed component without inventing one out of
-- the percentage. Fixed defaults to 0, so setting only the percent behaves exactly like
-- a plain percentage.
--
-- Both default to 0: a country that has not been priced yet takes no fee. The failure
-- mode of the other default -- charging a salon a fee nobody configured -- is a refund
-- and an apology.
--
-- NUMERIC(5,2) caps the percent at 999.99, so the CHECK, not the type, is what keeps it
-- sane. Fee is computed in the application (round(amount * percent / 100) + fixed) and
-- clamped to the charge amount there; a fee larger than the payment is rejected by
-- Stripe rather than silently reversing the split.
ALTER TABLE supported_countries
    ADD COLUMN IF NOT EXISTS platform_fee_percent NUMERIC(5,2)  NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS platform_fee_fixed   NUMERIC(10,2) NOT NULL DEFAULT 0;

ALTER TABLE supported_countries
    DROP CONSTRAINT IF EXISTS chk_supported_countries_platform_fee;
ALTER TABLE supported_countries
    ADD CONSTRAINT chk_supported_countries_platform_fee
    CHECK (platform_fee_percent >= 0 AND platform_fee_percent <= 100
           AND platform_fee_fixed >= 0);

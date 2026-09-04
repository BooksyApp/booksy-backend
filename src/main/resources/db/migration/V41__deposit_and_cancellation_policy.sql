-- #244 / #302 / #308: deposit + cancellation policy. Every column is a no-op for an
-- existing business (0 / false / null), so behaviour is unchanged until an owner sets
-- a policy. Enforcement (deposit-gated PENDING bookings, late-cancel fees on the
-- cancel paths) is wired in a follow-up — this migration + the settings surface land
-- first so parallel payment-module work doesn't collide.
-- (V41 is deliberately ahead of the contiguous run; Flyway applies it in order.)

ALTER TABLE businesses ADD COLUMN IF NOT EXISTS deposit_percent           NUMERIC(5, 2)  NOT NULL DEFAULT 0;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS cancellation_window_hours INTEGER        NOT NULL DEFAULT 0;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS late_cancellation_fee     NUMERIC(10, 2) NOT NULL DEFAULT 0;

-- per-service override of the business deposit percent (null = fall back to the business)
ALTER TABLE services ADD COLUMN IF NOT EXISTS deposit_percent NUMERIC(5, 2);

ALTER TABLE appointments ADD COLUMN IF NOT EXISTS deposit_amount NUMERIC(10, 2) NOT NULL DEFAULT 0;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS deposit_paid   BOOLEAN        NOT NULL DEFAULT false;

ALTER TABLE businesses ADD CONSTRAINT chk_business_deposit_percent CHECK (deposit_percent >= 0 AND deposit_percent <= 100);
ALTER TABLE businesses ADD CONSTRAINT chk_business_cancel_window   CHECK (cancellation_window_hours >= 0);
ALTER TABLE businesses ADD CONSTRAINT chk_business_late_fee        CHECK (late_cancellation_fee >= 0);

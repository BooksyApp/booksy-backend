-- #230 / #288: a business-owner registration now provisions a business, and the
-- dashboard walks a short onboarding wizard. Track where each business is in it.
-- No-op for existing businesses: they default to the first step, not "completed",
-- so the wizard simply shows up next login (harmless — nothing is gated on it).

ALTER TABLE businesses
    ADD COLUMN IF NOT EXISTS onboarding_step      VARCHAR(20) NOT NULL DEFAULT 'PROFILE',
    ADD COLUMN IF NOT EXISTS onboarding_completed BOOLEAN     NOT NULL DEFAULT FALSE;

ALTER TABLE businesses
    ADD CONSTRAINT chk_business_onboarding_step
    CHECK (onboarding_step IN ('PROFILE', 'HOURS', 'STAFF', 'SERVICES', 'DONE'));

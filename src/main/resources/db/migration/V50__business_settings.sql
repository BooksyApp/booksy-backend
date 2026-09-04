-- #292: business branding + booking-rule settings. All no-op defaults so existing
-- businesses behave exactly as before (booking allowed, no lead time, 1y horizon,
-- no forced confirmation).

ALTER TABLE businesses
    ADD COLUMN IF NOT EXISTS logo_url              VARCHAR(500),
    ADD COLUMN IF NOT EXISTS primary_color         VARCHAR(9),
    ADD COLUMN IF NOT EXISTS booking_page_slug     VARCHAR(80),
    ADD COLUMN IF NOT EXISTS min_lead_time_minutes INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS max_advance_days      INTEGER NOT NULL DEFAULT 365,
    ADD COLUMN IF NOT EXISTS allow_online_booking  BOOLEAN NOT NULL DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS require_confirmation  BOOLEAN NOT NULL DEFAULT FALSE;

CREATE UNIQUE INDEX IF NOT EXISTS uq_businesses_booking_slug
    ON businesses (lower(booking_page_slug)) WHERE booking_page_slug IS NOT NULL;

ALTER TABLE businesses ADD CONSTRAINT chk_business_primary_color
    CHECK (primary_color IS NULL OR primary_color ~ '^#[0-9A-Fa-f]{6}$') NOT VALID;

ALTER TABLE businesses ADD CONSTRAINT chk_business_lead_horizon
    CHECK (min_lead_time_minutes >= 0 AND max_advance_days BETWEEN 1 AND 3650) NOT VALID;

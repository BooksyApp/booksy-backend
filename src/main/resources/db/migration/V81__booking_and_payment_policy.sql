-- salon-hub Setup pointed at working pages instead of settings: "Sales & receipts" opened
-- the POS, "Services & pricing" opened the catalogue. Those are the job, not the controls
-- for it. These are the controls that were missing.
--
-- Online booking: a salon closing for a month, or one that only takes bookings by phone,
-- had no way to stop the customer app taking them. Nothing but deleting its services.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS online_booking_enabled BOOLEAN NOT NULL DEFAULT TRUE;

-- The least notice a booking may be made with. This was a constant in the availability
-- calculation; a barber who can take someone in ten minutes and a spa that needs a day to
-- prepare a room are both wrong at 30 minutes.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS min_booking_notice_minutes INTEGER NOT NULL DEFAULT 30;

-- How far ahead the calendar goes. 180 days matches what the app already offered.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS max_booking_days_ahead INTEGER NOT NULL DEFAULT 180;

-- What the till offers. Stored as a comma-separated list because the set is small and
-- fixed; a join table for three values would be ceremony.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS accepted_payment_methods VARCHAR(200) NOT NULL DEFAULT 'CASH,CARD';

ALTER TABLE businesses ADD CONSTRAINT chk_min_notice CHECK (min_booking_notice_minutes BETWEEN 0 AND 10080);
ALTER TABLE businesses ADD CONSTRAINT chk_max_days_ahead CHECK (max_booking_days_ahead BETWEEN 1 AND 365);

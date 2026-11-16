-- A-25: where a booking came from, so booqi can measure the bookings it brings a salon.
-- Rows before this migration stay NULL ("unknown"): it cannot be reconstructed, which is
-- exactly why it is recorded from now on.
--   web   - a customer booked online (booqi-web / customer app)
--   hub   - the salon entered it in its panel (incl. walk-in quick sale)
--   admin - booqi ops created it
--   api   - an integration
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS booking_source VARCHAR(16);
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointments_booking_source;
ALTER TABLE appointments ADD CONSTRAINT chk_appointments_booking_source
    CHECK (booking_source IS NULL OR booking_source IN ('web', 'hub', 'admin', 'api'));

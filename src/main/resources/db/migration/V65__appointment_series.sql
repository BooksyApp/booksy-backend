-- #278: recurring/repeat client bookings had no concept of a "series" at all — every
-- appointment was booked one at a time, every visit. A NULL series_id means "not part
-- of a recurring series" (the vast majority of existing/ad-hoc rows); a recurring
-- booking request stamps every occurrence it creates with the same series_id so the
-- whole batch can later be found and mass-cancelled ("cancel remaining series").
ALTER TABLE appointments ADD COLUMN series_id UUID;

CREATE INDEX idx_appointments_series_id ON appointments (series_id) WHERE series_id IS NOT NULL;

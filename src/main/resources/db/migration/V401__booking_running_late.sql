-- "Running late": the customer tells the salon how many minutes; the hub reads it off the booking.
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS late_minutes INTEGER;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS late_noted_at TIMESTAMP;

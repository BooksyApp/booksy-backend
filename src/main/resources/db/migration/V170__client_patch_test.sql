-- FG-W4-01: patch-test date on the client record. A client with an allergy note or a
-- patch test date gets a warning icon on their bookings in the salon calendar.
ALTER TABLE clients ADD COLUMN IF NOT EXISTS patch_test_date DATE;

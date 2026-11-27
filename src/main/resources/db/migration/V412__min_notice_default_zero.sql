-- The minimum booking notice is off by default: a salon turns it on itself in its profile when it wants one.
-- Rows still holding the old built-in default (30) were never chosen by the owner, so they move to 0 too.
ALTER TABLE businesses ALTER COLUMN min_booking_notice_minutes SET DEFAULT 0;
UPDATE businesses SET min_booking_notice_minutes = 0 WHERE min_booking_notice_minutes = 30;

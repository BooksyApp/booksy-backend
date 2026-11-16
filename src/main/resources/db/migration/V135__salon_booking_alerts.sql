-- LR-01: the salon's own switch for "a customer booked / cancelled / moved a booking" emails.
-- On by default: until now a salon heard about online bookings only by opening the calendar.
ALTER TABLE business_notification_settings
    ADD COLUMN IF NOT EXISTS salon_alerts BOOLEAN NOT NULL DEFAULT TRUE;

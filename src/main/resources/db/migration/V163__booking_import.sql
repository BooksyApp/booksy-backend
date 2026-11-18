-- FG-W2-03: future bookings moved in from another calendar (ICS or CSV). They are stored like any
-- booking, but never e-mailed and never picked up by the automatic reminders.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointments_booking_source;
ALTER TABLE appointments ADD CONSTRAINT chk_appointments_booking_source
    CHECK (booking_source IS NULL OR booking_source IN
           ('web', 'web_marketplace', 'web_link', 'qr', 'hub', 'admin', 'api', 'import'));

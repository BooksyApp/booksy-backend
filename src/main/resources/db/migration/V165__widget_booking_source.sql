-- FG-W3-05: bookings made through the salon's website widget carry booking_source = 'widget'.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointments_booking_source;
ALTER TABLE appointments ADD CONSTRAINT chk_appointments_booking_source
    CHECK (booking_source IS NULL OR booking_source IN
           ('web', 'web_marketplace', 'web_link', 'qr', 'hub', 'admin', 'api', 'import', 'widget'));

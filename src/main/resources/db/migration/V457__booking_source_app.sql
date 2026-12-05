-- Customer mobile app bookings carry their own booking_source (app_ios / app_android), so mobile is measurable.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointments_booking_source;
ALTER TABLE appointments ADD CONSTRAINT chk_appointments_booking_source
    CHECK (booking_source IS NULL OR booking_source IN
           ('web', 'web_marketplace', 'web_link', 'qr', 'hub', 'admin', 'api', 'import', 'widget', 'app_ios', 'app_android'));

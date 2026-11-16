-- R02: split online bookings by channel. Old 'web' rows stay as they are (and the customer app
-- still writes 'web'); the booking flow on booqi-web now records where the customer came from.
--   web_marketplace - booqi search / home / category pages
--   web_link        - the salon's own link (website, Instagram bio)
--   qr              - a scan of the salon's QR code
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointments_booking_source;
ALTER TABLE appointments ADD CONSTRAINT chk_appointments_booking_source
    CHECK (booking_source IS NULL OR booking_source IN
           ('web', 'web_marketplace', 'web_link', 'qr', 'hub', 'admin', 'api'));

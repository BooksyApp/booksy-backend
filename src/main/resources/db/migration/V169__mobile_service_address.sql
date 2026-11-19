-- FG-W3-02: mobile (at-home) services. The salon sets a fixed travel fee and a free-text
-- service area per mobile service; the customer gives an address on the booking, and the
-- travel fee is added to the booking price and recorded on it.
ALTER TABLE services ADD COLUMN IF NOT EXISTS travel_fee NUMERIC(10, 2);
ALTER TABLE services ADD COLUMN IF NOT EXISTS service_area VARCHAR(500);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS client_address VARCHAR(500);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS travel_fee NUMERIC(10, 2);

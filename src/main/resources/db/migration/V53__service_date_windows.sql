-- #277: an optional bookable date window for a service (seasonal offerings, limited
-- promotions). Both NULL (the default) = always available, so this is a no-op for
-- every existing service.
ALTER TABLE services ADD COLUMN IF NOT EXISTS available_from DATE;
ALTER TABLE services ADD COLUMN IF NOT EXISTS available_to   DATE;

ALTER TABLE services ADD CONSTRAINT chk_services_date_window
    CHECK (available_from IS NULL OR available_to IS NULL OR available_from <= available_to) NOT VALID;

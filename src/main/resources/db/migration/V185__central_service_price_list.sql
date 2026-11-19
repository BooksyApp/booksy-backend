-- FG-W5-10: an owner pushes services from one salon to the others. A pushed service
-- carries the same central_link_id on every salon it lives in. central_pushed_price is the
-- price last pushed: a salon whose price differs from it has overridden it locally.
-- central_price_locked means the owner locked the price, so no salon may override it.
ALTER TABLE services ADD COLUMN IF NOT EXISTS central_link_id UUID;
ALTER TABLE services ADD COLUMN IF NOT EXISTS central_price_locked BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE services ADD COLUMN IF NOT EXISTS central_pushed_price NUMERIC(10, 2);

CREATE UNIQUE INDEX IF NOT EXISTS uq_services_business_central_link
    ON services (business_id, central_link_id) WHERE central_link_id IS NOT NULL;

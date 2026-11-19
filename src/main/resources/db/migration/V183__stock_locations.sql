-- FG-W5-05: several stock locations (warehouses) per salon.
--
-- Every salon gets one default location, and its existing stock levels move into it. The
-- default location is the one the existing endpoints (sales, deliveries, counts without a
-- location) work on, so single-location salons see no change.
--
-- products.quantity_on_hand keeps meaning "stock at the default location": a trigger copies
-- it into stock_levels, so the default location's row is always the same number. Other
-- locations live only in stock_levels.

CREATE TABLE IF NOT EXISTS stock_locations (
    id           BIGSERIAL    PRIMARY KEY,
    public_id    UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id  BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name         VARCHAR(120) NOT NULL,
    is_default   BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at   TIMESTAMP    NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_stock_locations_public_id ON stock_locations (public_id);
CREATE UNIQUE INDEX IF NOT EXISTS ux_stock_locations_default ON stock_locations (business_id) WHERE is_default;

INSERT INTO stock_locations (business_id, name, is_default)
SELECT b.id, 'Main', TRUE FROM businesses b
WHERE NOT EXISTS (SELECT 1 FROM stock_locations l WHERE l.business_id = b.id AND l.is_default);

-- A salon created later gets its default location too.
CREATE OR REPLACE FUNCTION booqi_default_stock_location() RETURNS trigger AS $$
BEGIN
    INSERT INTO stock_locations (business_id, name, is_default)
    SELECT NEW.id, 'Main', TRUE
    WHERE NOT EXISTS (SELECT 1 FROM stock_locations l WHERE l.business_id = NEW.id AND l.is_default);
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_businesses_default_stock_location ON businesses;
CREATE TRIGGER trg_businesses_default_stock_location AFTER INSERT ON businesses
    FOR EACH ROW EXECUTE FUNCTION booqi_default_stock_location();

CREATE TABLE IF NOT EXISTS stock_levels (
    product_id        BIGINT   NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    location_id       BIGINT   NOT NULL REFERENCES stock_locations (id) ON DELETE CASCADE,
    business_id       BIGINT   NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    quantity_on_hand  INTEGER  NOT NULL DEFAULT 0,
    PRIMARY KEY (product_id, location_id),
    CONSTRAINT chk_stock_levels_non_negative CHECK (quantity_on_hand >= 0)
);
CREATE INDEX IF NOT EXISTS idx_stock_levels_location ON stock_levels (location_id);

-- Existing stock moves into the default location.
INSERT INTO stock_levels (product_id, location_id, business_id, quantity_on_hand)
SELECT p.id, l.id, p.business_id, p.quantity_on_hand
FROM products p JOIN stock_locations l ON l.business_id = p.business_id AND l.is_default
ON CONFLICT (product_id, location_id) DO NOTHING;

-- Keeps the default location's row equal to products.quantity_on_hand, whoever writes it.
CREATE OR REPLACE FUNCTION booqi_sync_default_stock() RETURNS trigger AS $$
BEGIN
    INSERT INTO stock_levels (product_id, location_id, business_id, quantity_on_hand)
    SELECT NEW.id, l.id, NEW.business_id, NEW.quantity_on_hand
    FROM stock_locations l WHERE l.business_id = NEW.business_id AND l.is_default
    ON CONFLICT (product_id, location_id) DO UPDATE SET quantity_on_hand = EXCLUDED.quantity_on_hand;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;
DROP TRIGGER IF EXISTS trg_products_sync_default_stock ON products;
CREATE TRIGGER trg_products_sync_default_stock AFTER INSERT OR UPDATE OF quantity_on_hand, business_id ON products
    FOR EACH ROW EXECUTE FUNCTION booqi_sync_default_stock();

-- Movements record where they happened. Old ones happened at the default location.
ALTER TABLE stock_movements ADD COLUMN IF NOT EXISTS location_id BIGINT REFERENCES stock_locations (id);
UPDATE stock_movements m SET location_id = l.id
FROM stock_locations l WHERE l.business_id = m.business_id AND l.is_default AND m.location_id IS NULL;
CREATE INDEX IF NOT EXISTS idx_stock_movements_location ON stock_movements (location_id, created_at DESC);

ALTER TABLE stock_movements DROP CONSTRAINT IF EXISTS chk_stock_reason;
ALTER TABLE stock_movements ADD CONSTRAINT chk_stock_reason CHECK (reason IN
    ('SALE','SERVICE','DELIVERY','COUNT','WASTE','RETURN','ADJUSTMENT','TRANSFER'));

-- A transfer between two locations: the record of who moved what from where to where. The two
-- movements that change the stock carry reason TRANSFER.
CREATE TABLE IF NOT EXISTS stock_transfers (
    id                BIGSERIAL    PRIMARY KEY,
    public_id         UUID         NOT NULL DEFAULT gen_random_uuid(),
    business_id       BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    product_id        BIGINT       NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    from_location_id  BIGINT       NOT NULL REFERENCES stock_locations (id) ON DELETE CASCADE,
    to_location_id    BIGINT       NOT NULL REFERENCES stock_locations (id) ON DELETE CASCADE,
    quantity          INTEGER      NOT NULL,
    note              VARCHAR(255),
    created_at        TIMESTAMP    NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_stock_transfers_quantity CHECK (quantity > 0),
    CONSTRAINT chk_stock_transfers_locations CHECK (from_location_id <> to_location_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_stock_transfers_public_id ON stock_transfers (public_id);
CREATE INDEX IF NOT EXISTS idx_stock_transfers_business ON stock_transfers (business_id, created_at DESC);

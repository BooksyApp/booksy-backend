-- "Inventory" in the manager app was the add-on editor with a different title: no SKU, no
-- quantity, no reorder level — nothing an owner clicking Inventory expects. Stock is a
-- different thing from a service extra, so it gets its own table.
CREATE TABLE IF NOT EXISTS products (
    id             BIGSERIAL PRIMARY KEY,
    business_id    BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name           VARCHAR(255)  NOT NULL,
    sku            VARCHAR(64),
    brand          VARCHAR(255),
    -- What the salon paid, and what it sells for. Both, because the margin is the whole
    -- reason a salon stocks anything.
    cost_price     NUMERIC(10,2) NOT NULL DEFAULT 0,
    sale_price     NUMERIC(10,2) NOT NULL DEFAULT 0,
    quantity       INTEGER       NOT NULL DEFAULT 0,
    -- Below this, the product is flagged as running out.
    reorder_level  INTEGER       NOT NULL DEFAULT 0,
    unit           VARCHAR(32),
    active         BOOLEAN       NOT NULL DEFAULT true,
    created_at     TIMESTAMP     NOT NULL DEFAULT now(),
    updated_at     TIMESTAMP     NOT NULL DEFAULT now(),

    CONSTRAINT chk_product_quantity CHECK (quantity >= 0),
    CONSTRAINT chk_product_prices   CHECK (cost_price >= 0 AND sale_price >= 0)
);
CREATE INDEX IF NOT EXISTS idx_products_business ON products (business_id, active);
CREATE UNIQUE INDEX IF NOT EXISTS uq_products_business_sku
    ON products (business_id, UPPER(sku)) WHERE sku IS NOT NULL AND sku <> '';

-- Every change to a count, and why. A quantity with no history is a number nobody trusts.
CREATE TABLE IF NOT EXISTS stock_movements (
    id         BIGSERIAL PRIMARY KEY,
    product_id BIGINT       NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    delta      INTEGER      NOT NULL,
    reason     VARCHAR(32)  NOT NULL,
    note       VARCHAR(255),
    created_at TIMESTAMP    NOT NULL DEFAULT now(),

    CONSTRAINT chk_stock_reason CHECK (reason IN ('DELIVERY','SALE','USED','CORRECTION','WASTE'))
);
CREATE INDEX IF NOT EXISTS idx_stock_movements_product ON stock_movements (product_id, created_at DESC);

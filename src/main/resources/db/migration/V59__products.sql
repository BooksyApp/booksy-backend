-- #290: retail product sales (shampoo, styling products) alongside services are
-- standard salon revenue on Fresha/Booksy; there was no product/SKU/stock model
-- anywhere in the schema, so a business couldn't sell or reconcile physical
-- inventory through the platform at all.
CREATE TABLE products (
    id                    BIGSERIAL PRIMARY KEY,
    business_id           BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name                  VARCHAR(255)   NOT NULL,
    sku                   VARCHAR(100),
    price                 DECIMAL(10, 2) NOT NULL DEFAULT 0,
    quantity_on_hand      INTEGER        NOT NULL DEFAULT 0,
    low_stock_threshold   INTEGER        NOT NULL DEFAULT 5,
    is_active             BOOLEAN        NOT NULL DEFAULT true,
    created_at            TIMESTAMP      DEFAULT NOW(),
    updated_at            TIMESTAMP      DEFAULT NOW(),
    CONSTRAINT chk_products_price_non_negative CHECK (price >= 0),
    CONSTRAINT chk_products_quantity_non_negative CHECK (quantity_on_hand >= 0)
);

CREATE INDEX idx_products_business_id ON products (business_id);

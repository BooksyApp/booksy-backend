-- FG-W6-05 / FG-W6-06 / FG-W6-09 (Stripe, test mode first): gift cards sold online, client wallet
-- top-up, and the "order and pick up" shop. Money amounts are always worked out on the server.

-- Per-salon switches and limits for the three online products. Everything is off until the salon
-- turns it on, and stays hidden anyway while the platform has no Stripe keys.
CREATE TABLE IF NOT EXISTS online_sales_settings (
    business_id           BIGINT         PRIMARY KEY REFERENCES businesses (id) ON DELETE CASCADE,
    gift_cards_enabled    BOOLEAN        NOT NULL DEFAULT FALSE,
    gift_card_min         NUMERIC(10, 2) NOT NULL DEFAULT 10,
    gift_card_max         NUMERIC(10, 2) NOT NULL DEFAULT 500,
    gift_card_presets     VARCHAR(120)   NOT NULL DEFAULT '25,50,100',
    wallet_enabled        BOOLEAN        NOT NULL DEFAULT FALSE,
    wallet_min            NUMERIC(10, 2) NOT NULL DEFAULT 5,
    wallet_max            NUMERIC(10, 2) NOT NULL DEFAULT 500,
    updated_at            TIMESTAMP      NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_online_gift_range CHECK (gift_card_min > 0 AND gift_card_max >= gift_card_min),
    CONSTRAINT chk_online_wallet_range CHECK (wallet_min > 0 AND wallet_max >= wallet_min)
);

-- FG-W6-05: a gift card bought on the salon page. The card itself is created by the webhook, once.
CREATE TABLE IF NOT EXISTS gift_card_orders (
    id                    BIGSERIAL      PRIMARY KEY,
    public_id             UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id           BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    buyer_email           VARCHAR(255)   NOT NULL,
    buyer_name            VARCHAR(160),
    amount                NUMERIC(10, 2) NOT NULL CHECK (amount > 0),
    currency              VARCHAR(3)     NOT NULL,
    recipient_name        VARCHAR(120)   NOT NULL,
    recipient_email       VARCHAR(255)   NOT NULL,
    message               VARCHAR(500),
    locale                VARCHAR(5),
    status                VARCHAR(10)    NOT NULL DEFAULT 'PENDING',   -- PENDING | PAID
    stripe_session_id     VARCHAR(255),
    stripe_payment_intent VARCHAR(255),
    gift_card_id          BIGINT         REFERENCES gift_cards (id),
    created_at            TIMESTAMP      NOT NULL DEFAULT NOW(),
    paid_at               TIMESTAMP,
    CONSTRAINT chk_gift_card_order_status CHECK (status IN ('PENDING', 'PAID'))
);
CREATE INDEX IF NOT EXISTS idx_gift_card_orders_business ON gift_card_orders (business_id, created_at DESC);

ALTER TABLE gift_cards ADD COLUMN IF NOT EXISTS source VARCHAR(10) NOT NULL DEFAULT 'COUNTER';   -- COUNTER | ONLINE
ALTER TABLE gift_cards ADD COLUMN IF NOT EXISTS order_id BIGINT REFERENCES gift_card_orders (id);

-- FG-W6-06: a client's wallet reuses the FG-W6-07 ledger. Debt-side rows (DEBT, SPEND, TOPUP_REFUND)
-- add to what the client owes; credit-side rows (SETTLEMENT, TOPUP, SPEND_RETURN) take away from it.
-- Balance = credit - debt, so a positive balance is credit and a negative one is debt.
ALTER TABLE client_balance_entries DROP CONSTRAINT IF EXISTS chk_client_balance_kind;
ALTER TABLE client_balance_entries ADD CONSTRAINT chk_client_balance_kind
    CHECK (kind IN ('DEBT', 'SETTLEMENT', 'TOPUP', 'TOPUP_REFUND', 'SPEND', 'SPEND_RETURN'));
ALTER TABLE client_balance_entries ALTER COLUMN kind TYPE VARCHAR(16);
ALTER TABLE client_balance_entries ADD COLUMN IF NOT EXISTS topup_id BIGINT;
ALTER TABLE client_balance_entries ADD COLUMN IF NOT EXISTS shop_order_id BIGINT;

CREATE TABLE IF NOT EXISTS wallet_topups (
    id                    BIGSERIAL      PRIMARY KEY,
    public_id             UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id           BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    client_id             BIGINT         NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    buyer_email           VARCHAR(255)   NOT NULL,
    amount                NUMERIC(10, 2) NOT NULL CHECK (amount > 0),
    refunded_amount       NUMERIC(10, 2) NOT NULL DEFAULT 0,
    currency              VARCHAR(3)     NOT NULL,
    status                VARCHAR(10)    NOT NULL DEFAULT 'PENDING',   -- PENDING | PAID
    stripe_session_id     VARCHAR(255),
    stripe_payment_intent VARCHAR(255),
    created_at            TIMESTAMP      NOT NULL DEFAULT NOW(),
    paid_at               TIMESTAMP,
    CONSTRAINT chk_wallet_topup_status CHECK (status IN ('PENDING', 'PAID')),
    CONSTRAINT chk_wallet_topup_refunded CHECK (refunded_amount >= 0 AND refunded_amount <= amount)
);
CREATE INDEX IF NOT EXISTS idx_wallet_topups_client ON wallet_topups (client_id);

ALTER TABLE sale_payments DROP CONSTRAINT IF EXISTS chk_sale_payment_method;
ALTER TABLE sale_payments ADD CONSTRAINT chk_sale_payment_method CHECK (method IN
    ('CASH','CARD_TERMINAL','CHECK','GIFT_CARD','PACKAGE','MEMBERSHIP','POINTS','VISIT_REWARD','PREPAID','ONLINE','WALLET'));

-- FG-W6-09: the online shop. A product is on the salon page only when the salon marks it.
ALTER TABLE products ADD COLUMN IF NOT EXISTS sell_online BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE IF NOT EXISTS shop_orders (
    id                    BIGSERIAL      PRIMARY KEY,
    public_id             UUID           NOT NULL DEFAULT gen_random_uuid() UNIQUE,
    business_id           BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    client_id             BIGINT         REFERENCES clients (id) ON DELETE SET NULL,
    buyer_email           VARCHAR(255)   NOT NULL,
    buyer_name            VARCHAR(160),
    locale                VARCHAR(5),
    total                 NUMERIC(10, 2) NOT NULL CHECK (total > 0),
    wallet_amount         NUMERIC(10, 2) NOT NULL DEFAULT 0,
    card_amount           NUMERIC(10, 2) NOT NULL DEFAULT 0,
    currency              VARCHAR(3)     NOT NULL,
    status                VARCHAR(16)    NOT NULL DEFAULT 'PENDING_PAYMENT',
    stripe_session_id     VARCHAR(255),
    stripe_payment_intent VARCHAR(255),
    stripe_refund_id      VARCHAR(255),
    created_at            TIMESTAMP      NOT NULL DEFAULT NOW(),
    paid_at               TIMESTAMP,
    ready_at              TIMESTAMP,
    picked_up_at          TIMESTAMP,
    cancelled_at          TIMESTAMP,
    CONSTRAINT chk_shop_order_status CHECK (status IN
        ('PENDING_PAYMENT', 'PAID', 'READY', 'PICKED_UP', 'CANCELLED', 'EXPIRED')),
    CONSTRAINT chk_shop_order_split CHECK (wallet_amount >= 0 AND card_amount >= 0
        AND wallet_amount + card_amount = total)
);
CREATE INDEX IF NOT EXISTS idx_shop_orders_business ON shop_orders (business_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_shop_orders_buyer ON shop_orders (LOWER(buyer_email));

CREATE TABLE IF NOT EXISTS shop_order_items (
    id          BIGSERIAL      PRIMARY KEY,
    order_id    BIGINT         NOT NULL REFERENCES shop_orders (id) ON DELETE CASCADE,
    product_id  BIGINT         NOT NULL REFERENCES products (id),
    name        VARCHAR(255)   NOT NULL,
    unit_price  NUMERIC(10, 2) NOT NULL,
    quantity    INTEGER        NOT NULL CHECK (quantity > 0)
);
CREATE INDEX IF NOT EXISTS idx_shop_order_items_order ON shop_order_items (order_id);
CREATE INDEX IF NOT EXISTS idx_shop_order_items_product ON shop_order_items (product_id);

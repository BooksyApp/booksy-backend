-- The money layer. Stripe could take a deposit and issue a refund; everything a salon
-- does with money after that was missing. Twelve gaps, one migration, because they share
-- the same three tables and splitting them would mean six migrations that cannot be
-- deployed independently anyway.

-- ---------------------------------------------------------------------------
-- VAT. No tax rate existed anywhere. In Poland a registered salon must show it.
--
-- prices_include_tax decides which way the arithmetic runs: gross-inclusive (the price
-- on the menu is what the customer pays, tax is extracted from it) is the norm in the EU;
-- the other way round is the norm in the US. Getting this wrong silently misstates every
-- invoice, so it is explicit rather than assumed.
-- ---------------------------------------------------------------------------
-- businesses.tax_rate has existed since V17 as a FRACTION (0.0825 = 8.25%), constrained
-- to 0..1, while BusinessUpdateRequest has validated the same field as 0..100 — so any
-- salon that typed a real VAT rate had its update rejected by a check constraint with no
-- explanation. One number, two units, and nothing read it either way.
--
-- Settle it as a percent, which is what every screen and every invoice shows. Existing
-- values are fractions by construction (the old constraint made anything else impossible),
-- so scaling them is exact.
-- Order matters here. Going straight to NUMERIC(5,2) would round 0.0825 to 0.08 before
-- it could be scaled, turning 8.25% into 8%; multiplying first would overflow
-- NUMERIC(5,4), whose ceiling is 9.9999. So widen, scale, then settle on the final type.
ALTER TABLE businesses DROP CONSTRAINT IF EXISTS chk_businesses_tax_rate;
ALTER TABLE businesses ALTER COLUMN tax_rate TYPE NUMERIC(9,4);
UPDATE businesses SET tax_rate = tax_rate * 100 WHERE tax_rate > 0 AND tax_rate <= 1;
ALTER TABLE businesses ALTER COLUMN tax_rate TYPE NUMERIC(5,2);
ALTER TABLE businesses ADD CONSTRAINT chk_businesses_tax_rate
    CHECK (tax_rate >= 0 AND tax_rate <= 100);

ALTER TABLE businesses ADD COLUMN IF NOT EXISTS prices_include_tax BOOLEAN      NOT NULL DEFAULT TRUE;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS tax_number         VARCHAR(64);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS legal_name         VARCHAR(255);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS legal_address      VARCHAR(500);

-- A salon selling both services (23% in Poland) and retail sometimes needs two rates.
-- NULL means "use the salon's rate", which is what almost every line will do.
ALTER TABLE services ADD COLUMN IF NOT EXISTS tax_rate NUMERIC(5,2);

-- The tax actually charged on a sale, frozen at the moment of the sale. Recomputing it
-- later from the business's current rate would rewrite history every time a rate changes.
ALTER TABLE sales      ADD COLUMN IF NOT EXISTS tax_amount   NUMERIC(10,2) NOT NULL DEFAULT 0;
ALTER TABLE sales      ADD COLUMN IF NOT EXISTS tax_rate     NUMERIC(5,2)  NOT NULL DEFAULT 0;
ALTER TABLE sale_items ADD COLUMN IF NOT EXISTS tax_rate     NUMERIC(5,2);
ALTER TABLE sale_items ADD COLUMN IF NOT EXISTS tax_amount   NUMERIC(10,2);

-- ---------------------------------------------------------------------------
-- Invoices. The app shared a plain-text receipt; a business customer needs a numbered
-- document with a tax number on it, and the numbering has to be gapless per salon per
-- year or it is not an invoice.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS invoice_sequences (
    business_id BIGINT  NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    year        INTEGER NOT NULL,
    last_number INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (business_id, year)
);

CREATE TABLE IF NOT EXISTS invoices (
    id              BIGSERIAL PRIMARY KEY,
    business_id     BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    sale_id         BIGINT        REFERENCES sales (id) ON DELETE SET NULL,
    booking_id      BIGINT,
    number          VARCHAR(40)   NOT NULL,
    issued_on       DATE          NOT NULL DEFAULT CURRENT_DATE,
    -- Everything below is a snapshot. A salon that changes its address next month must
    -- not change what an invoice issued today says.
    seller_name     VARCHAR(255),
    seller_address  VARCHAR(500),
    seller_tax_no   VARCHAR(64),
    buyer_name      VARCHAR(255),
    buyer_address   VARCHAR(500),
    buyer_tax_no    VARCHAR(64),
    buyer_email     VARCHAR(255),
    currency        VARCHAR(3),
    net_amount      NUMERIC(10,2) NOT NULL DEFAULT 0,
    tax_amount      NUMERIC(10,2) NOT NULL DEFAULT 0,
    gross_amount    NUMERIC(10,2) NOT NULL DEFAULT 0,
    tax_rate        NUMERIC(5,2)  NOT NULL DEFAULT 0,
    -- The lines as JSON rather than a child table: an invoice line is never queried on
    -- its own, only rendered with the invoice it belongs to.
    lines           TEXT,
    status          VARCHAR(20)   NOT NULL DEFAULT 'ISSUED',
    voided_reason   VARCHAR(255),
    created_at      TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_invoice_status CHECK (status IN ('ISSUED','VOID'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_invoices_business_number ON invoices (business_id, number);
CREATE INDEX IF NOT EXISTS idx_invoices_sale ON invoices (sale_id);
CREATE INDEX IF NOT EXISTS idx_invoices_business_issued ON invoices (business_id, issued_on);

-- ---------------------------------------------------------------------------
-- Tips. sales.tip_amount has existed since the baseline, but a tip that belongs to the
-- salon rather than to the person who earned it is worse than no tip field at all.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sale_tips (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    sale_id     BIGINT        REFERENCES sales (id) ON DELETE CASCADE,
    booking_id  BIGINT,
    staff_id    BIGINT        REFERENCES staff (id) ON DELETE SET NULL,
    amount      NUMERIC(10,2) NOT NULL,
    -- CASH is owed to the staff member out of the drawer; CARD came in with the payment
    -- and is owed to them at payroll. The distinction is the whole point of the table.
    method      VARCHAR(20)   NOT NULL DEFAULT 'CARD',
    paid_out    BOOLEAN       NOT NULL DEFAULT FALSE,
    paid_out_at TIMESTAMP,
    created_at  TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_sale_tip_amount CHECK (amount >= 0)
);
CREATE INDEX IF NOT EXISTS idx_sale_tips_business_staff ON sale_tips (business_id, staff_id);
CREATE INDEX IF NOT EXISTS idx_sale_tips_sale ON sale_tips (sale_id);

-- What the customer app is allowed to offer at checkout. A salon that does not take tips
-- should not be asked for one.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS tips_enabled  BOOLEAN     NOT NULL DEFAULT TRUE;
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS tip_presets   VARCHAR(64) NOT NULL DEFAULT '10,15,20';

-- ---------------------------------------------------------------------------
-- The cash drawer. The day's takings were recorded and nothing reconciled them against
-- the notes in the till, which is the one check that catches both theft and mistakes.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS cash_drawer_sessions (
    id               BIGSERIAL PRIMARY KEY,
    business_id      BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    opened_by        BIGINT,
    opened_at        TIMESTAMP     NOT NULL DEFAULT now(),
    opening_float    NUMERIC(10,2) NOT NULL DEFAULT 0,
    closed_by        BIGINT,
    closed_at        TIMESTAMP,
    -- What the till says should be there, frozen at close.
    expected_cash    NUMERIC(10,2),
    -- What was actually counted.
    counted_cash     NUMERIC(10,2),
    -- counted - expected. Stored rather than derived so a later correction to a sale
    -- cannot silently change a variance somebody already signed off.
    variance         NUMERIC(10,2),
    notes            TEXT,
    status           VARCHAR(20)   NOT NULL DEFAULT 'OPEN',
    CONSTRAINT chk_drawer_status CHECK (status IN ('OPEN','CLOSED'))
);
CREATE INDEX IF NOT EXISTS idx_drawer_business_status ON cash_drawer_sessions (business_id, status);

-- Money in and out that is not a sale: a float top-up, paying a window cleaner, a
-- staff tip paid out of the drawer. Without these the variance is always wrong.
CREATE TABLE IF NOT EXISTS cash_drawer_movements (
    id          BIGSERIAL PRIMARY KEY,
    session_id  BIGINT        NOT NULL REFERENCES cash_drawer_sessions (id) ON DELETE CASCADE,
    business_id BIGINT        NOT NULL,
    direction   VARCHAR(8)    NOT NULL,
    amount      NUMERIC(10,2) NOT NULL,
    reason      VARCHAR(255),
    created_by  BIGINT,
    created_at  TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_movement_direction CHECK (direction IN ('IN','OUT')),
    CONSTRAINT chk_movement_amount CHECK (amount > 0)
);
CREATE INDEX IF NOT EXISTS idx_drawer_movements_session ON cash_drawer_movements (session_id);

-- Which drawer session a sale was rung up in, so closing one can total its cash.
ALTER TABLE sales ADD COLUMN IF NOT EXISTS drawer_session_id BIGINT;

-- ---------------------------------------------------------------------------
-- Deposit forfeits. The rules already forfeit a deposit on a no-show. Nothing recorded
-- that it had happened, so a salon could not see the money it had kept.
-- ---------------------------------------------------------------------------
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS deposit_forfeited_at     TIMESTAMP;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS deposit_forfeited_amount NUMERIC(10,2);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS deposit_forfeit_reason   VARCHAR(255);
CREATE INDEX IF NOT EXISTS idx_appointments_forfeited
    ON appointments (business_id, deposit_forfeited_at) WHERE deposit_forfeited_at IS NOT NULL;

-- ---------------------------------------------------------------------------
-- A card on file. Every deposit was a fresh checkout, including for a customer who had
-- already paid this way four times.
--
-- Only Stripe's ids are stored. A card number never reaches this database.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS customer_payment_methods (
    id                 BIGSERIAL PRIMARY KEY,
    user_id            BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    stripe_customer_id VARCHAR(255) NOT NULL,
    stripe_method_id   VARCHAR(255) NOT NULL,
    brand              VARCHAR(32),
    last4              VARCHAR(4),
    exp_month          INTEGER,
    exp_year           INTEGER,
    is_default         BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at         TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_payment_method_stripe ON customer_payment_methods (stripe_method_id);
CREATE INDEX IF NOT EXISTS idx_payment_methods_user ON customer_payment_methods (user_id);

-- ---------------------------------------------------------------------------
-- Failed payment recovery. A declined card ended the flow: nothing retried, nothing
-- emailed, and the slot was released as if the customer had walked away.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS payment_attempts (
    id             BIGSERIAL PRIMARY KEY,
    booking_id     BIGINT       NOT NULL,
    business_id    BIGINT,
    user_id        BIGINT,
    amount         NUMERIC(10,2),
    currency       VARCHAR(3),
    status         VARCHAR(20)  NOT NULL DEFAULT 'FAILED',
    failure_code   VARCHAR(64),
    failure_message VARCHAR(500),
    attempts       INTEGER      NOT NULL DEFAULT 1,
    -- The slot stays held until this passes, so a customer whose card was declined at
    -- 20:59 still has their Saturday morning when they fix it at 21:04.
    hold_expires_at TIMESTAMP,
    next_retry_at   TIMESTAMP,
    last_reminder_at TIMESTAMP,
    resolved_at     TIMESTAMP,
    created_at      TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT chk_payment_attempt_status CHECK (status IN ('FAILED','RETRYING','RECOVERED','ABANDONED'))
);
CREATE INDEX IF NOT EXISTS idx_payment_attempts_booking ON payment_attempts (booking_id);
CREATE INDEX IF NOT EXISTS idx_payment_attempts_open
    ON payment_attempts (next_retry_at) WHERE resolved_at IS NULL;

-- ---------------------------------------------------------------------------
-- Payouts. The salon could see what it had taken online and had no way to know what
-- would reach its bank, when, or what had been deducted on the way.
-- ---------------------------------------------------------------------------
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS platform_fee_percent NUMERIC(5,2);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS payout_iban          VARCHAR(64);
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS payout_account_name  VARCHAR(255);
-- Weekly on this weekday, ISO numbering, 1 = Monday.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS payout_day_of_week   INTEGER NOT NULL DEFAULT 2;
ALTER TABLE businesses ADD CONSTRAINT chk_payout_dow CHECK (payout_day_of_week BETWEEN 1 AND 7);

-- The platform's default cut, overridden per salon by businesses.platform_fee_percent.
INSERT INTO platform_settings (key, value) VALUES
    ('payouts.fee_percent',  '0'),
    ('payouts.delay_days',   '3')
ON CONFLICT (key) DO NOTHING;

CREATE TABLE IF NOT EXISTS payout_batches (
    id            BIGSERIAL PRIMARY KEY,
    business_id   BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    period_start  DATE          NOT NULL,
    period_end    DATE          NOT NULL,
    currency      VARCHAR(3),
    gross_amount  NUMERIC(10,2) NOT NULL DEFAULT 0,
    refund_amount NUMERIC(10,2) NOT NULL DEFAULT 0,
    fee_amount    NUMERIC(10,2) NOT NULL DEFAULT 0,
    net_amount    NUMERIC(10,2) NOT NULL DEFAULT 0,
    status        VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    expected_on   DATE,
    paid_at       TIMESTAMP,
    reference     VARCHAR(100),
    created_at    TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_payout_status CHECK (status IN ('PENDING','IN_TRANSIT','PAID','FAILED'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_payout_period ON payout_batches (business_id, period_start, period_end);
CREATE INDEX IF NOT EXISTS idx_payout_business_status ON payout_batches (business_id, status);

-- One line per thing that moved the payout: a booking paid, a refund taken back out,
-- the platform's fee. This is the "what was deducted" the salon could not see.
CREATE TABLE IF NOT EXISTS payout_items (
    id          BIGSERIAL PRIMARY KEY,
    batch_id    BIGINT        NOT NULL REFERENCES payout_batches (id) ON DELETE CASCADE,
    booking_id  BIGINT,
    refund_id   BIGINT,
    kind        VARCHAR(20)   NOT NULL,
    description VARCHAR(255),
    amount      NUMERIC(10,2) NOT NULL,
    occurred_on DATE,
    CONSTRAINT chk_payout_item_kind CHECK (kind IN ('SALE','REFUND','FEE','ADJUSTMENT'))
);
CREATE INDEX IF NOT EXISTS idx_payout_items_batch ON payout_items (batch_id);

-- A declined card is a state the appointment can be in. Before this, a booking waiting on
-- a retry had to pretend to be PENDING, which is also what a booking waiting on the salon
-- looks like — so nothing could tell "we are holding this for you" from "we have not got
-- round to it".
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_payment_status;
ALTER TABLE appointments ADD CONSTRAINT chk_payment_status
    CHECK (payment_status IN ('PENDING', 'PENDING_DEPOSIT', 'PAID', 'FAILED', 'REFUNDED', 'WAIVED')
           OR payment_status IS NULL);

-- ---------------------------------------------------------------------------
-- Why a booking was cancelled.
--
-- A salon saw that somebody had cancelled and never why, which is the useful half: three
-- "too expensive" in a week is a pricing problem, three "booked somewhere else" is a
-- competition problem, and three "I picked the wrong time" is a problem with this app.
-- ---------------------------------------------------------------------------
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS cancellation_reason      VARCHAR(40);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS cancellation_note        VARCHAR(500);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS cancelled_by             VARCHAR(20);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS cancelled_at             TIMESTAMP;
CREATE INDEX IF NOT EXISTS idx_appointments_cancel_reason
    ON appointments (business_id, cancellation_reason) WHERE cancellation_reason IS NOT NULL;

-- The salon's own day: the rota, the client's history, what stock a service eats, what
-- the salon spends, and what it owes its people.
--
-- These are one migration because they are one job — a manager sits down on a Sunday and
-- does all of it — and because splitting them would produce seven migrations that cannot
-- be deployed independently anyway.

-- ---------------------------------------------------------------------------
-- Client notes that persist.
--
-- clients.notes has existed since the first migration as one TEXT box, which is where a
-- colour formula goes to be overwritten by the next person who types in it. A stylist
-- needs the formula on every visit, an allergy on every visit, and a preference that is
-- not either of those — three different lifetimes in one field.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS client_notes (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    client_id   BIGINT      NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    -- FORMULA survives every visit, ALLERGY is a warning, PREFERENCE is how they like it,
    -- VISIT is about one appointment and ages out of usefulness on its own.
    kind        VARCHAR(20) NOT NULL DEFAULT 'NOTE',
    body        TEXT        NOT NULL,
    -- A pinned note is shown on the appointment itself, not just on the client record.
    pinned      BOOLEAN     NOT NULL DEFAULT FALSE,
    appointment_id BIGINT,
    author_id   BIGINT,
    author_name VARCHAR(255),
    created_at  TIMESTAMP   NOT NULL DEFAULT now(),
    updated_at  TIMESTAMP   NOT NULL DEFAULT now(),
    CONSTRAINT chk_client_note_kind CHECK (kind IN ('NOTE','FORMULA','ALLERGY','PREFERENCE','VISIT'))
);
CREATE INDEX IF NOT EXISTS idx_client_notes_client ON client_notes (client_id, pinned DESC, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_client_notes_business ON client_notes (business_id);

-- ---------------------------------------------------------------------------
-- Before and after. The record of the work, with nowhere to put it.
--
-- A URL rather than an upload, the same decision the cover photo made: this system has no
-- file storage, and a salon pasting a link to an image it already hosts beats no photos.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS client_photos (
    id             BIGSERIAL PRIMARY KEY,
    business_id    BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    client_id      BIGINT       NOT NULL REFERENCES clients (id) ON DELETE CASCADE,
    appointment_id BIGINT,
    url            VARCHAR(1000) NOT NULL,
    kind           VARCHAR(10)  NOT NULL DEFAULT 'AFTER',
    caption        VARCHAR(255),
    taken_on       DATE         NOT NULL DEFAULT CURRENT_DATE,
    created_at     TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT chk_client_photo_kind CHECK (kind IN ('BEFORE','AFTER'))
);
CREATE INDEX IF NOT EXISTS idx_client_photos_client ON client_photos (client_id, taken_on DESC);

-- ---------------------------------------------------------------------------
-- Timesheets. Hours worked were not recorded anywhere, so payroll happened in a
-- spreadsheet and the platform could not tell a busy stylist from an absent one.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS time_entries (
    id           BIGSERIAL PRIMARY KEY,
    business_id  BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    staff_id     BIGINT      NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    work_date    DATE        NOT NULL DEFAULT CURRENT_DATE,
    clock_in     TIMESTAMP   NOT NULL,
    clock_out    TIMESTAMP,
    break_minutes INTEGER    NOT NULL DEFAULT 0,
    -- Filled at clock-out and frozen: recomputing from the timestamps later would change
    -- a number somebody has already been paid on.
    worked_minutes INTEGER,
    note         VARCHAR(255),
    -- A manager correcting a forgotten clock-out must be visible as a correction.
    edited_by    BIGINT,
    edited_at    TIMESTAMP,
    created_at   TIMESTAMP   NOT NULL DEFAULT now(),
    CONSTRAINT chk_time_entry_breaks CHECK (break_minutes >= 0)
);
CREATE INDEX IF NOT EXISTS idx_time_entries_staff_date ON time_entries (staff_id, work_date);
CREATE INDEX IF NOT EXISTS idx_time_entries_open
    ON time_entries (business_id) WHERE clock_out IS NULL;

-- What each person is paid, so hours and commission can become a number.
ALTER TABLE staff ADD COLUMN IF NOT EXISTS hourly_rate  NUMERIC(10,2);
ALTER TABLE staff ADD COLUMN IF NOT EXISTS monthly_wage NUMERIC(10,2);

-- ---------------------------------------------------------------------------
-- Payroll. Commission per staff member was calculated and never turned into what to pay
-- them, which is the only form of it anybody can act on.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS payroll_runs (
    id           BIGSERIAL PRIMARY KEY,
    business_id  BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    period_start DATE          NOT NULL,
    period_end   DATE          NOT NULL,
    status       VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    total_amount NUMERIC(12,2) NOT NULL DEFAULT 0,
    approved_by  BIGINT,
    approved_at  TIMESTAMP,
    created_at   TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_payroll_status CHECK (status IN ('DRAFT','APPROVED','PAID'))
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_payroll_period ON payroll_runs (business_id, period_start, period_end);

CREATE TABLE IF NOT EXISTS payroll_lines (
    id           BIGSERIAL PRIMARY KEY,
    run_id       BIGINT        NOT NULL REFERENCES payroll_runs (id) ON DELETE CASCADE,
    staff_id     BIGINT        NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    -- Every component kept apart, because "why is my pay this number" is the question
    -- payroll exists to answer.
    hours        NUMERIC(8,2)  NOT NULL DEFAULT 0,
    base_pay     NUMERIC(10,2) NOT NULL DEFAULT 0,
    commission   NUMERIC(10,2) NOT NULL DEFAULT 0,
    tips         NUMERIC(10,2) NOT NULL DEFAULT 0,
    adjustment   NUMERIC(10,2) NOT NULL DEFAULT 0,
    total        NUMERIC(10,2) NOT NULL DEFAULT 0,
    note         VARCHAR(255)
);
CREATE INDEX IF NOT EXISTS idx_payroll_lines_run ON payroll_lines (run_id);

-- ---------------------------------------------------------------------------
-- Recurring blocks. Lunch every day and a supplier every Tuesday were entered one at a
-- time, for ever, which is how they stopped being entered at all.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS recurring_blocks (
    id           BIGSERIAL PRIMARY KEY,
    business_id  BIGINT      NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    -- Null means the whole salon: a supplier delivery blocks everybody, lunch does not.
    staff_id     BIGINT      REFERENCES staff (id) ON DELETE CASCADE,
    label        VARCHAR(120) NOT NULL,
    -- ISO weekday, 1 = Monday. One row per day, so "weekdays only" is five rows and each
    -- can be deleted on its own.
    day_of_week  INTEGER     NOT NULL,
    start_time   TIME        NOT NULL,
    end_time     TIME        NOT NULL,
    valid_from   DATE        NOT NULL DEFAULT CURRENT_DATE,
    valid_to     DATE,
    is_active    BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMP   NOT NULL DEFAULT now(),
    CONSTRAINT chk_recurring_dow CHECK (day_of_week BETWEEN 1 AND 7),
    CONSTRAINT chk_recurring_times CHECK (start_time < end_time)
);
CREATE INDEX IF NOT EXISTS idx_recurring_blocks_business ON recurring_blocks (business_id, day_of_week) WHERE is_active;

-- ---------------------------------------------------------------------------
-- What a service consumes.
--
-- Products and stock have existed since V59, and selling a bottle decrements it — but a
-- colour that uses 60ml of tube stock decremented nothing, which is most of what a salon
-- actually gets through.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS service_products (
    id         BIGSERIAL PRIMARY KEY,
    service_id BIGINT       NOT NULL,
    product_id BIGINT       NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    -- Fractional on purpose: a service uses a third of a tube, not one of them.
    quantity   NUMERIC(10,3) NOT NULL DEFAULT 1,
    created_at TIMESTAMP    NOT NULL DEFAULT now(),
    CONSTRAINT chk_service_product_qty CHECK (quantity > 0)
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_service_product ON service_products (service_id, product_id);
CREATE INDEX IF NOT EXISTS idx_service_products_product ON service_products (product_id);

-- Stock moves in both directions and the reason matters. quantity_on_hand alone could say
-- what was left and never how it got there, so a count that looked wrong could not be
-- explained or unpicked.
CREATE TABLE IF NOT EXISTS stock_movements (
    id           BIGSERIAL PRIMARY KEY,
    business_id  BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    product_id   BIGINT        NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    -- Negative takes stock out, positive puts it back.
    change       NUMERIC(10,3) NOT NULL,
    reason       VARCHAR(24)   NOT NULL,
    sale_id      BIGINT,
    appointment_id BIGINT,
    purchase_order_id BIGINT,
    note         VARCHAR(255),
    created_by   BIGINT,
    created_at   TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_stock_reason CHECK (reason IN
        ('SALE','SERVICE','DELIVERY','COUNT','WASTE','RETURN','ADJUSTMENT'))
);
CREATE INDEX IF NOT EXISTS idx_stock_movements_product ON stock_movements (product_id, created_at DESC);

-- ---------------------------------------------------------------------------
-- Where stock comes back from. Nothing knew how it went back up.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS suppliers (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT       NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    name        VARCHAR(255) NOT NULL,
    contact_name VARCHAR(255),
    email       VARCHAR(255),
    phone       VARCHAR(50),
    account_number VARCHAR(64),
    notes       TEXT,
    is_active   BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMP    NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_suppliers_business ON suppliers (business_id);

CREATE TABLE IF NOT EXISTS purchase_orders (
    id           BIGSERIAL PRIMARY KEY,
    business_id  BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    supplier_id  BIGINT        REFERENCES suppliers (id) ON DELETE SET NULL,
    reference    VARCHAR(60),
    status       VARCHAR(20)   NOT NULL DEFAULT 'DRAFT',
    ordered_on   DATE,
    expected_on  DATE,
    received_on  DATE,
    total_amount NUMERIC(10,2) NOT NULL DEFAULT 0,
    notes        TEXT,
    created_at   TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_po_status CHECK (status IN ('DRAFT','ORDERED','PARTIAL','RECEIVED','CANCELLED'))
);
CREATE INDEX IF NOT EXISTS idx_purchase_orders_business ON purchase_orders (business_id, status);

CREATE TABLE IF NOT EXISTS purchase_order_lines (
    id          BIGSERIAL PRIMARY KEY,
    order_id    BIGINT        NOT NULL REFERENCES purchase_orders (id) ON DELETE CASCADE,
    product_id  BIGINT        NOT NULL REFERENCES products (id) ON DELETE CASCADE,
    quantity    NUMERIC(10,3) NOT NULL,
    -- Kept apart from quantity so a part-delivery is a fact rather than an edit.
    received    NUMERIC(10,3) NOT NULL DEFAULT 0,
    unit_cost   NUMERIC(10,2) NOT NULL DEFAULT 0,
    CONSTRAINT chk_po_line_qty CHECK (quantity > 0)
);
CREATE INDEX IF NOT EXISTS idx_po_lines_order ON purchase_order_lines (order_id);

-- ---------------------------------------------------------------------------
-- Expenses. Revenue was tracked and cost was not, so nothing in this system could answer
-- whether a salon made money — which is the only question its owner is actually asking.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS expenses (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    supplier_id BIGINT        REFERENCES suppliers (id) ON DELETE SET NULL,
    category    VARCHAR(32)   NOT NULL DEFAULT 'OTHER',
    description VARCHAR(255),
    amount      NUMERIC(10,2) NOT NULL,
    tax_amount  NUMERIC(10,2) NOT NULL DEFAULT 0,
    spent_on    DATE          NOT NULL DEFAULT CURRENT_DATE,
    payment_method VARCHAR(24),
    -- A rent that recurs monthly is entered once. Null means a one-off.
    recurs_monthly BOOLEAN    NOT NULL DEFAULT FALSE,
    receipt_url VARCHAR(1000),
    note        TEXT,
    created_by  BIGINT,
    created_at  TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_expense_amount CHECK (amount >= 0),
    CONSTRAINT chk_expense_category CHECK (category IN
        ('RENT','STOCK','WAGES','UTILITIES','MARKETING','EQUIPMENT','INSURANCE','SOFTWARE','TRAVEL','FEES','OTHER'))
);
CREATE INDEX IF NOT EXISTS idx_expenses_business_date ON expenses (business_id, spent_on DESC);

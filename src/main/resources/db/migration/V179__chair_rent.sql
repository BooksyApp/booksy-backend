-- FG-W5-02: a staff member who rents a chair from the salon. The rent is an outgoing expense
-- (category RENT, written to expenses when it is marked paid). No online payment, no auto-charge.
--   WEEKLY   due_day = ISO weekday of the due date (1 = Monday ... 7 = Sunday)
--   MONTHLY  due_day = day of the month (1-28)
CREATE TABLE IF NOT EXISTS chair_rentals (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT        NOT NULL,
    staff_id    BIGINT        NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    period      VARCHAR(8)    NOT NULL,
    amount      NUMERIC(10, 2) NOT NULL,
    due_day     SMALLINT      NOT NULL,
    starts_on   DATE          NOT NULL,
    active      BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_chair_rental_staff UNIQUE (staff_id),
    CONSTRAINT chk_chair_rental_period CHECK (period IN ('WEEKLY', 'MONTHLY')),
    CONSTRAINT chk_chair_rental_amount CHECK (amount > 0),
    CONSTRAINT chk_chair_rental_due CHECK (
        (period = 'WEEKLY' AND due_day BETWEEN 1 AND 7) OR (period = 'MONTHLY' AND due_day BETWEEN 1 AND 28))
);

CREATE TABLE IF NOT EXISTS chair_rent_payments (
    id          BIGSERIAL PRIMARY KEY,
    rental_id   BIGINT        NOT NULL REFERENCES chair_rentals (id) ON DELETE CASCADE,
    due_on      DATE          NOT NULL,
    paid_on     DATE          NOT NULL,
    method      VARCHAR(24)   NOT NULL,
    amount      NUMERIC(10, 2) NOT NULL,
    expense_id  BIGINT,
    created_at  TIMESTAMP     NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_chair_rent_payment_due UNIQUE (rental_id, due_on)
);

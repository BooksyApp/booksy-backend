-- FG-W1-06 (rest): the monthly pay run takes advances off, and marking it paid writes the
-- amount as a salon expense (through the business ExpenseApi).
-- An advance is money handed to a staff member before payday. A run deducts what is still
-- outstanding (never more than the person earned in it); approving the run settles it, oldest
-- advance first, so the same advance cannot be taken off twice.
CREATE TABLE IF NOT EXISTS staff_advances (
    id          BIGSERIAL PRIMARY KEY,
    public_id   UUID          NOT NULL DEFAULT gen_random_uuid(),
    business_id BIGINT        NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    staff_id    BIGINT        NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    amount      NUMERIC(10,2) NOT NULL,
    repaid      NUMERIC(10,2) NOT NULL DEFAULT 0,
    given_on    DATE          NOT NULL,
    note        VARCHAR(255),
    created_at  TIMESTAMP     NOT NULL DEFAULT now(),
    CONSTRAINT chk_staff_advance_amount CHECK (amount > 0),
    CONSTRAINT chk_staff_advance_repaid CHECK (repaid >= 0 AND repaid <= amount)
);
CREATE UNIQUE INDEX IF NOT EXISTS ux_staff_advances_public_id ON staff_advances (public_id);
CREATE INDEX IF NOT EXISTS idx_staff_advances_staff ON staff_advances (business_id, staff_id, given_on);

ALTER TABLE payroll_lines ADD COLUMN IF NOT EXISTS advances NUMERIC(10,2) NOT NULL DEFAULT 0;

ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS paid_at     DATE;
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS paid_method VARCHAR(24);
ALTER TABLE payroll_runs ADD COLUMN IF NOT EXISTS expense_id  BIGINT;

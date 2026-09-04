-- #17 (salon-hub): commissions.payment_id has referenced a "payments" table since
-- V1__baseline.sql, but that table was never created — the whole "record a commission
-- payout to a staff member" feature had no backend at all. Confirmed live: the manager
-- UI's Commissions tab crashed the entire page (GET .../payments/business/{id}/staff/{id}
-- 404'd, surfaced as a 500 by the generic exception handler) as soon as an owner
-- selected a specific staffer, and "Create Payment" (POST /api/payments) had nowhere
-- to go either.

CREATE TABLE commission_payments (
    id                BIGSERIAL PRIMARY KEY,
    business_id       BIGINT         NOT NULL REFERENCES businesses (id) ON DELETE CASCADE,
    staff_id          BIGINT         NOT NULL REFERENCES staff (id) ON DELETE CASCADE,
    amount            DECIMAL(10, 2) NOT NULL DEFAULT 0,
    method            VARCHAR(20)    NOT NULL DEFAULT 'CASH',
    status            VARCHAR(20)    NOT NULL DEFAULT 'PROCESSED',
    payment_date      DATE           NOT NULL DEFAULT CURRENT_DATE,
    period_start      DATE,
    period_end        DATE,
    reference_number  VARCHAR(100),
    notes             TEXT,
    created_at        TIMESTAMP      DEFAULT NOW(),
    updated_at        TIMESTAMP      DEFAULT NOW()
);

CREATE INDEX idx_commission_payments_business_staff ON commission_payments (business_id, staff_id);

-- Safe to add now: every existing commissions row has payment_id IS NULL (nothing could
-- ever populate it — this is the first time a payments table has existed).
ALTER TABLE commissions
    ADD CONSTRAINT fk_commissions_payment_id
    FOREIGN KEY (payment_id) REFERENCES commission_payments (id) ON DELETE SET NULL;

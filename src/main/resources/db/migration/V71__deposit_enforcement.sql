-- #302: #244 already computes and records the required deposit, but never collects
-- it or blocks the booking on payment — deposit-based no-show protection was still
-- entirely absent. Product decision (v1 scope): keep auto-confirming the slot (the
-- real no-show protection is holding the slot at all, not gating on a payment
-- round-trip) but require the deposit checkout to be created at booking time; a
-- scheduled job later auto-cancels a booking whose deposit was never paid within a
-- short window, freeing the slot for someone who will.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_payment_status;
ALTER TABLE appointments ADD CONSTRAINT chk_payment_status
    CHECK (payment_status IN ('PENDING', 'PENDING_DEPOSIT', 'PAID', 'REFUNDED', 'WAIVED') OR payment_status IS NULL);

-- When the deposit checkout session was created — the enforcement job's expiry
-- window is measured from here, not created_at (which the JPA entity never mapped).
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS deposit_requested_at TIMESTAMP;

-- The DepositEnforcementService job scans for expired PENDING_DEPOSIT rows every few
-- minutes — keep that scan off a sequential table read as appointments grow.
CREATE INDEX IF NOT EXISTS idx_appointments_deposit_enforcement
    ON appointments (payment_status, deposit_requested_at)
    WHERE payment_status = 'PENDING_DEPOSIT';

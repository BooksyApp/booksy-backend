-- Fair "any master" assignment + multi-service basket.
-- How a salon wants "no preference" bookings handed out. FAIR_EARNINGS is the default.
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS staff_assignment_mode VARCHAR(16) NOT NULL DEFAULT 'FAIR_EARNINGS';
ALTER TABLE businesses ADD CONSTRAINT chk_staff_assignment_mode
    CHECK (staff_assignment_mode IN ('FAIR_EARNINGS', 'ROUND_ROBIN', 'PRIORITY'));
-- Two different masters may work on one customer at the same time (off by default).
ALTER TABLE businesses ADD COLUMN IF NOT EXISTS allow_parallel_services BOOLEAN NOT NULL DEFAULT FALSE;
-- Order for PRIORITY mode (lowest first, NULL last).
ALTER TABLE staff ADD COLUMN IF NOT EXISTS assignment_priority INTEGER;
-- True when the system, not the customer, picked the master.
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS staff_auto_assigned BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX IF NOT EXISTS idx_appointments_staff_auto_assigned
    ON appointments (staff_id, created_at) WHERE staff_auto_assigned;

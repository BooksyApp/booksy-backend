-- #270: NO_SHOW was referenced in analytics and the state machine but nothing could
-- ever set it — chk_appointment_status rejected it. Allow it.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS chk_appointment_status;
ALTER TABLE appointments ADD CONSTRAINT chk_appointment_status
    CHECK (status IN ('PENDING', 'CONFIRMED', 'COMPLETED', 'CANCELLED', 'NO_SHOW'));

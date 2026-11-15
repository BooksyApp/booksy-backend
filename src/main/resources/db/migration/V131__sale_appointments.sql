-- One ticket for a whole multi-service visit: a sale used to carry a single
-- appointment id (sales.appointment_id), so a visit with N services was rung up as N
-- sales. sales.appointment_id stays as the primary (first) appointment for everything
-- that already reads it; this table lists every appointment the sale settled.
CREATE TABLE IF NOT EXISTS sale_appointments (
    sale_id        BIGINT NOT NULL REFERENCES sales (id) ON DELETE CASCADE,
    appointment_id BIGINT NOT NULL REFERENCES appointments (id) ON DELETE CASCADE,
    PRIMARY KEY (sale_id, appointment_id)
);

CREATE INDEX IF NOT EXISTS idx_sale_appointments_appointment ON sale_appointments (appointment_id);

-- Which appointment's service a ticket line is, so the transaction detail and the
-- commission can follow each service to the person who did it.
ALTER TABLE sale_items ADD COLUMN IF NOT EXISTS appointment_id BIGINT;

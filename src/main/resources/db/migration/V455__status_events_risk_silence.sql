-- Booking status history going forward: one row per status change, written by a trigger so every code path
-- (salon, customer, admin, scheduler) is covered. The trigger can never break a status change (errors are swallowed).
CREATE TABLE IF NOT EXISTS appointment_status_events (
    id             BIGSERIAL PRIMARY KEY,
    appointment_id BIGINT       NOT NULL,
    at             TIMESTAMP    NOT NULL DEFAULT now(),
    from_status    VARCHAR(24),
    to_status      VARCHAR(24)  NOT NULL,
    by             VARCHAR(255)
);
CREATE INDEX IF NOT EXISTS idx_appt_status_events_appt ON appointment_status_events (appointment_id, at);

CREATE OR REPLACE FUNCTION record_appointment_status_event() RETURNS trigger AS $$
BEGIN
    BEGIN
        IF NEW.status IS DISTINCT FROM OLD.status THEN
            INSERT INTO appointment_status_events (appointment_id, from_status, to_status, by)
            VALUES (NEW.id, OLD.status, NEW.status, NULLIF(current_setting('booqi.actor', true), ''));
        END IF;
    EXCEPTION WHEN OTHERS THEN
        NULL;
    END;
    RETURN NULL;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS appointments_status_event ON appointments;
CREATE TRIGGER appointments_status_event AFTER UPDATE OF status ON appointments
    FOR EACH ROW WHEN (OLD.status IS DISTINCT FROM NEW.status)
    EXECUTE FUNCTION record_appointment_status_event();

-- "Bağla" on a risk signal: the subject stays out of the risk lists until until_at.
CREATE TABLE IF NOT EXISTS risk_silences (
    id          BIGSERIAL PRIMARY KEY,
    signal      VARCHAR(40)  NOT NULL,
    subject_key VARCHAR(255) NOT NULL,
    reason      VARCHAR(255) NOT NULL,
    created_by  VARCHAR(255) NOT NULL,
    created_at  TIMESTAMP    NOT NULL DEFAULT now(),
    until_at    TIMESTAMP    NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_risk_silences_lookup ON risk_silences (signal, subject_key, until_at DESC);

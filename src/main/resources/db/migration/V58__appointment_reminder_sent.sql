-- #241: no appointment reminder mechanism existed anywhere — no scheduled job to
-- find upcoming appointments, no reminder event type/template. This column lets the
-- new reminder job mark an appointment once its reminder has fired, so a job that
-- runs every N minutes never re-sends it.
ALTER TABLE appointments ADD COLUMN reminder_sent BOOLEAN NOT NULL DEFAULT false;

CREATE INDEX idx_appointments_reminder_pending
    ON appointments (appointment_date, start_time)
    WHERE reminder_sent = false AND status <> 'CANCELLED';

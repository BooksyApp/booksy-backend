-- Salon settings that the service form showed but never stored.
--
-- client_questions: JSON array [{"text": "...", "required": true}] asked at booking.
-- message_to_client: shown after booking and in the confirmation email.
-- parallel_clients: how many clients one staff member can take at once for this service
--   (1 = one at a time, the default; 0 = no limit).
ALTER TABLE services ADD COLUMN IF NOT EXISTS client_questions TEXT;
ALTER TABLE services ADD COLUMN IF NOT EXISTS message_to_client TEXT;
ALTER TABLE services ADD COLUMN IF NOT EXISTS parallel_clients INTEGER NOT NULL DEFAULT 1;
-- Percent VAT for this service; NULL = use the business's own tax rate.
ALTER TABLE services ADD COLUMN IF NOT EXISTS tax_rate NUMERIC(5,2);

-- The customer's answers, as a snapshot: [{"question": "...", "answer": "..."}].
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS client_answers TEXT;

-- A booking of a service that allows parallel clients may overlap another one on the same
-- staff member. Like is_class (V68), the flag is snapshotted on the row because an exclusion
-- constraint cannot join to services; the capacity itself is enforced in application code.
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS allows_parallel BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE appointments DROP CONSTRAINT IF EXISTS no_overlap_booking;
ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
    EXCLUDE USING gist (
        staff_id WITH =,
        appointment_date WITH =,
        tsrange(appointment_date + start_time, appointment_date + end_time, '[)') WITH &&
    )
    WHERE (status <> 'CANCELLED'
           AND start_time IS NOT NULL AND end_time IS NOT NULL
           AND staff_id IS NOT NULL
           AND NOT is_class
           AND NOT allows_parallel);

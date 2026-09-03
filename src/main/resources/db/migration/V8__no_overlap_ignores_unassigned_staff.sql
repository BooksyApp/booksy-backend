-- #156: staff_id = 0 (and NULL) means "no staff assigned yet". The no_overlap_booking
-- exclusion constraint keyed on staff_id WITH =, so every unassigned booking was
-- treated as the same resource and two of them at the same time on the same day
-- collided with a spurious 409. Restrict the constraint to real staff ids.

ALTER TABLE appointments DROP CONSTRAINT IF EXISTS no_overlap_booking;

ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
    EXCLUDE USING gist (
        staff_id WITH =,
        appointment_date WITH =,
        tsrange(appointment_date + start_time, appointment_date + end_time, '[)') WITH &&
    )
    WHERE (status <> 'CANCELLED'
           AND start_time IS NOT NULL AND end_time IS NOT NULL
           AND staff_id IS NOT NULL AND staff_id <> 0);

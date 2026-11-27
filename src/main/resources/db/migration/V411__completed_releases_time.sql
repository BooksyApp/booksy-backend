-- A completed visit no longer holds its planned time. A visit can only be completed now or earlier, so any part of its
-- window that is still in the future means it finished early (or was checked out ahead) and the stylist is free again.
-- The slot engine and the write guards treat COMPLETED like CANCELLED / NO_SHOW; the exclusion constraint must match,
-- or a time the app offers would be refused by the database. The predicate covers fewer rows, so it cannot fail.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS no_overlap_booking;
ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
    EXCLUDE USING gist (
        staff_id WITH =,
        appointment_date WITH =,
        tsrange(appointment_date + start_time, appointment_date + end_time, '[)') WITH &&
    )
    WHERE (status NOT IN ('CANCELLED', 'NO_SHOW', 'COMPLETED')
           AND start_time IS NOT NULL AND end_time IS NOT NULL
           AND staff_id IS NOT NULL
           AND NOT is_class
           AND NOT allows_parallel
           AND NOT override_applied);

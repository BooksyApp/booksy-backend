-- #280: no capacity concept existed for a service, and the staff-conflict check
-- treated ANY overlap on a staff member as a hard conflict — structurally 1
-- staff : 1 client : 1 slot, so a group class (fitness, workshop) was unreachable.
--
-- Product decision (v1 scope): a class is a service flagged is_class with a
-- max_participants capacity. Each participant gets their OWN appointments row (same
-- business/staff/service/date/time, different client) — no new "class session"
-- entity — so every existing piece of machinery (cancel, notifications, calendar
-- feed, reminders) works on a class booking for free.
ALTER TABLE services ADD COLUMN is_class BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE services ADD COLUMN max_participants INTEGER;

-- Critical: the no_overlap_booking EXCLUDE constraint (V1/V8/V18) would otherwise
-- reject the 2nd+ participant's row outright — two non-cancelled rows for the same
-- staff + date with overlapping time ranges are always rejected, with no notion of
-- "these overlapping rows are deliberately the same class session". A GiST exclusion
-- constraint's WHERE predicate can only reference columns of the table itself (it
-- can't join to services), so snapshot is_class onto the appointment row and exempt
-- is_class rows from the constraint — matching the same pattern V8 already used to
-- exempt unassigned-staff bookings. Capacity/other-conflict enforcement for class
-- rows then happens entirely in application code (CustomerBookingService).
ALTER TABLE appointments ADD COLUMN is_class BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE appointments DROP CONSTRAINT IF EXISTS no_overlap_booking;

-- Reproduces V18's current predicate (staff_id IS NOT NULL, no more "<> 0" guard —
-- unassigned bookings carry a real NULL since V18) plus the new "AND NOT is_class".
ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
    EXCLUDE USING gist (
        staff_id WITH =,
        appointment_date WITH =,
        tsrange(appointment_date + start_time, appointment_date + end_time, '[)') WITH &&
    )
    WHERE (status <> 'CANCELLED'
           AND start_time IS NOT NULL AND end_time IS NOT NULL
           AND staff_id IS NOT NULL
           AND NOT is_class);

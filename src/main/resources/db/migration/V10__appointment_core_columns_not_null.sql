-- #129: appointment_date / start_time / end_time / status were nullable at the DB
-- level; a booking with a null date or time was structurally allowed and only an
-- ad-hoc controller check stood in the way. Every code path that inserts an
-- appointment already sets all four.
--
-- status has a default; backfill any legacy null before tightening. Date/time have
-- no sensible default — if a null-date row somehow exists this migration fails
-- loudly (deliberately) so it gets looked at rather than masked.

UPDATE appointments SET status = 'PENDING' WHERE status IS NULL;

ALTER TABLE appointments
    ALTER COLUMN appointment_date SET NOT NULL,
    ALTER COLUMN start_time       SET NOT NULL,
    ALTER COLUMN end_time         SET NOT NULL,
    ALTER COLUMN status           SET NOT NULL;

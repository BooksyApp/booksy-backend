-- A waitlist entry ends one of two ways: the person gives up, or they get their
-- appointment. Only the first had a status, so somebody the salon booked in stayed on the
-- list as WAITING and was emailed "a slot opened" on every later cancellation — for an
-- appointment they already have.
--
-- BOOKED is kept distinct from CANCELLED because they mean opposite things to a salon
-- looking at why its list is shrinking.
ALTER TABLE waitlist_entries DROP CONSTRAINT IF EXISTS chk_waitlist_status;
ALTER TABLE waitlist_entries ADD CONSTRAINT chk_waitlist_status
    CHECK (status IN ('WAITING', 'NOTIFIED', 'BOOKED', 'EXPIRED', 'CANCELLED'));

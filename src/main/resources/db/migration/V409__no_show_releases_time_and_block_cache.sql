-- Exact per-staff availability (docs/availability-algorithm.md).
--
-- 1) A no-show gives its time back. It can only be recorded once the visit has started, and from
--    then on the stylist is free for the rest of that window: the slot engine
--    (AvailabilityCalculationService.releasesTime) and every write guard now treat NO_SHOW like
--    CANCELLED, so the exclusion constraint has to as well, or a time the app offers would be
--    refused by the database. The new predicate covers a subset of the old rows, so re-adding the
--    constraint cannot fail on existing data.
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS no_overlap_booking;
ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
    EXCLUDE USING gist (
        staff_id WITH =,
        appointment_date WITH =,
        tsrange(appointment_date + start_time, appointment_date + end_time, '[)') WITH &&
    )
    WHERE (status NOT IN ('CANCELLED', 'NO_SHOW')
           AND start_time IS NOT NULL AND end_time IS NOT NULL
           AND staff_id IS NOT NULL
           AND NOT is_class
           AND NOT allows_parallel
           AND NOT override_applied);

-- 2) The slot cache (V134) is keyed by the salon's availability version. Recurring blocks (lunch,
--    salon-wide blocks) now take time out of the slot list, and add-on durations lengthen it when the
--    app sends addonIds, so changes to either must bump the version too.
DROP TRIGGER IF EXISTS availability_recurring_blocks ON recurring_blocks;
CREATE TRIGGER availability_recurring_blocks
    AFTER INSERT OR UPDATE OR DELETE ON recurring_blocks
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

DROP TRIGGER IF EXISTS availability_addons ON addons;
CREATE TRIGGER availability_addons
    AFTER INSERT OR UPDATE OR DELETE ON addons
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

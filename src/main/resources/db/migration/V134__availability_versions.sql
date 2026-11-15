-- SRE 2026-11-16: a per-salon "availability version" that every change to bookable time bumps.
--
-- Public free times (slots, staff availability, a salon page's "next free") are cached for a
-- few seconds; the cache key carries this version, so a change makes every cached answer for
-- that salon unreachable at once. The bump is done here, by triggers, so no writer can forget
-- it — JPA, JdbcTemplate, another module, an admin SQL fix all go through it. It is part of
-- the writer's transaction: a reader never sees the new version before the new data.
--
-- What changes availability (AvailabilityCalculationService's inputs): bookings, slot holds,
-- time off, shifts, staff working hours, the staff list, service length/padding/processing/
-- parallel clients/resources, staff-service assignment, business hours and closures, the
-- salon's booking policy (timezone, notice, booking window, online booking, suspension).
--
-- Bookings never trust the cache: CustomerBookingService.requireOfferedSlot recomputes live,
-- and the insert is guarded by WHERE NOT EXISTS + the no_overlap_booking constraint.

CREATE TABLE IF NOT EXISTS availability_versions (
    business_id BIGINT PRIMARY KEY,
    version     BIGINT      NOT NULL DEFAULT 0,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE OR REPLACE FUNCTION bump_availability(bid BIGINT) RETURNS void
LANGUAGE plpgsql AS $$
BEGIN
    IF bid IS NULL THEN
        RETURN;
    END IF;
    INSERT INTO availability_versions (business_id, version, updated_at)
    VALUES (bid, 1, now())
    ON CONFLICT (business_id)
        DO UPDATE SET version = availability_versions.version + 1, updated_at = now();
END;
$$;

-- TG_ARGV[0] says where the salon comes from:
--   'business' -> the row's business_id      'self'    -> the row's id (businesses)
--   'staff'    -> staff.business_id of staff_id  'service' -> services.business_id of service_id
--   'business_or_staff' -> business_id, else via staff_id (time_off.business_id is nullable)
CREATE OR REPLACE FUNCTION availability_changed() RETURNS trigger
LANGUAGE plpgsql AS $$
DECLARE
    r    JSONB;
    mode TEXT := TG_ARGV[0];
    bid  BIGINT;
BEGIN
    FOREACH r IN ARRAY ARRAY[
        CASE WHEN TG_OP IN ('INSERT', 'UPDATE') THEN to_jsonb(NEW) END,
        CASE WHEN TG_OP IN ('UPDATE', 'DELETE') THEN to_jsonb(OLD) END
    ] LOOP
        CONTINUE WHEN r IS NULL;
        bid := NULL;
        IF mode = 'self' THEN
            bid := (r ->> 'id')::BIGINT;
        ELSIF mode IN ('business', 'business_or_staff') THEN
            bid := (r ->> 'business_id')::BIGINT;
        END IF;
        IF bid IS NULL AND mode IN ('staff', 'business_or_staff') AND r ->> 'staff_id' IS NOT NULL THEN
            SELECT s.business_id INTO bid FROM staff s WHERE s.id = (r ->> 'staff_id')::BIGINT;
        ELSIF bid IS NULL AND mode = 'service' THEN
            SELECT v.business_id INTO bid FROM services v WHERE v.id = (r ->> 'service_id')::BIGINT;
        END IF;
        PERFORM bump_availability(bid);
    END LOOP;
    RETURN NULL;
END;
$$;

-- Bookings: only columns that decide whether time is taken (not reminders, payments, notes).
CREATE TRIGGER availability_appointments
    AFTER INSERT OR DELETE OR UPDATE OF business_id, staff_id, service_id, appointment_date, start_time,
        end_time, status, is_class, allows_parallel, override_applied, resource_type_id
    ON appointments FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_slot_holds
    AFTER INSERT OR UPDATE OR DELETE ON slot_holds
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_time_off
    AFTER INSERT OR UPDATE OR DELETE ON time_off
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business_or_staff');

CREATE TRIGGER availability_shifts
    AFTER INSERT OR UPDATE OR DELETE ON shifts
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_staff_working_hours
    AFTER INSERT OR UPDATE OR DELETE ON staff_working_hours
    FOR EACH ROW EXECUTE FUNCTION availability_changed('staff');

CREATE TRIGGER availability_staff
    AFTER INSERT OR UPDATE OR DELETE ON staff
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_services
    AFTER INSERT OR UPDATE OR DELETE ON services
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_service_staff_assignments
    AFTER INSERT OR UPDATE OR DELETE ON service_staff_assignments
    FOR EACH ROW EXECUTE FUNCTION availability_changed('service');

CREATE TRIGGER availability_business_hours
    AFTER INSERT OR UPDATE OR DELETE ON business_hours
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_business_hours_exceptions
    AFTER INSERT OR UPDATE OR DELETE ON business_hours_exceptions
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_resource_types
    AFTER INSERT OR UPDATE OR DELETE ON resource_types
    FOR EACH ROW EXECUTE FUNCTION availability_changed('business');

CREATE TRIGGER availability_businesses
    AFTER UPDATE OF timezone, min_booking_notice_minutes, max_booking_days_ahead, online_booking_enabled,
        allow_online_booking, suspended_at
    ON businesses FOR EACH ROW EXECUTE FUNCTION availability_changed('self');

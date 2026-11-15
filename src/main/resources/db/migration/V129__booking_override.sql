-- Salon-side booking override: a salon user with the BOOKING_OVERRIDE permission may save
-- a booking despite schedule conflicts (closed day, outside hours, staff time off, a
-- double-booking...) after an explicit confirm. The row records that it was forced, why
-- and by whom. Never set on the customer/public booking path.
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS override_applied BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS override_reason  VARCHAR(500);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS override_by      BIGINT;
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS override_by_name VARCHAR(255);
ALTER TABLE appointments ADD COLUMN IF NOT EXISTS override_at      TIMESTAMP;

-- A forced double-booking must be storable: exempt overridden rows from the exclusion
-- constraint (like is_class / allows_parallel). Non-overridden writes still collide with
-- them through the atomic NOT EXISTS in BookingAppointmentService.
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
           AND NOT allows_parallel
           AND NOT override_applied);

-- Managers get the new permission by default (existing and future salons).
UPDATE business_roles
   SET permissions = array_append(permissions, 'BOOKING_OVERRIDE')
 WHERE is_owner = FALSE AND name = 'Manager' AND NOT ('BOOKING_OVERRIDE' = ANY (permissions));

CREATE OR REPLACE FUNCTION seed_business_roles(b BIGINT) RETURNS VOID AS $$
BEGIN
    INSERT INTO business_roles (business_id, name, description, permissions, is_owner)
    VALUES (b, 'Owner', 'The salon''s owner. Everything, always.', '{}', TRUE)
    ON CONFLICT DO NOTHING;
    INSERT INTO business_roles (business_id, name, description, permissions)
    VALUES (b, 'Manager', 'Runs the salon day to day.',
            ARRAY['CALENDAR_ALL','BOOKINGS_ALL','BOOKING_OVERRIDE','TILL','REFUNDS','SALES_VIEW','CLIENTS_VIEW','CLIENTS_MANAGE',
                  'ANALYTICS','MONEY','CATALOG','TEAM','MARKETING','REVIEWS','SETTINGS'])
    ON CONFLICT DO NOTHING;
    INSERT INTO business_roles (business_id, name, description, permissions, is_default)
    VALUES (b, 'Staff', 'Their own calendar and the till.', ARRAY['TILL','CLIENTS_VIEW','CLIENTS_MANAGE'], TRUE)
    ON CONFLICT DO NOTHING;
END;
$$ LANGUAGE plpgsql;

-- #116 + #127: appointments had bare INTEGER key columns (business_id / staff_id /
-- service_id / client_id) with no referential integrity, while every other module
-- models these keys as BIGINT. This migration:
--   1. turns the int-0 "unassigned / none" sentinels into real NULLs,
--   2. nulls any key that points at a row which no longer exists (orphans),
--   3. widens the four key columns to BIGINT to match businesses/staff/services/clients.id,
--   4. adds FOREIGN KEY constraints (NOT VALID) so new/updated rows are always consistent.

-- ── 1. sentinel 0 -> NULL ───────────────────────────────────────────────────
-- staff_id = 0 has meant "unassigned" (see #156 / V8); client_id = 0 meant "walk-in,
-- no client record". Neither can satisfy a FK, and both are genuinely "no value".
UPDATE appointments SET staff_id   = NULL WHERE staff_id   = 0;
UPDATE appointments SET client_id  = NULL WHERE client_id  = 0;
UPDATE appointments SET service_id = NULL WHERE service_id = 0;
UPDATE appointments SET business_id = NULL WHERE business_id = 0;

-- ── 2. orphan keys -> NULL ─────────────────────────────────────────────────
-- So the NOT VALID constraints below can be VALIDATEd later with no manual cleanup.
UPDATE appointments a SET business_id = NULL
    WHERE business_id IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM businesses b WHERE b.id = a.business_id);
UPDATE appointments a SET staff_id = NULL
    WHERE staff_id IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM staff s WHERE s.id = a.staff_id);
UPDATE appointments a SET service_id = NULL
    WHERE service_id IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM services s WHERE s.id = a.service_id);
UPDATE appointments a SET client_id = NULL
    WHERE client_id IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM clients c WHERE c.id = a.client_id);

-- ── 3. widen to BIGINT ─────────────────────────────────────────────────────
-- The no_overlap_booking GiST exclusion constraint is keyed on staff_id; drop it
-- before the type change and recreate it afterwards (it no longer needs the
-- "staff_id <> 0" guard now that unassigned bookings carry a real NULL).
ALTER TABLE appointments DROP CONSTRAINT IF EXISTS no_overlap_booking;

ALTER TABLE appointments
    ALTER COLUMN business_id TYPE BIGINT,
    ALTER COLUMN staff_id    TYPE BIGINT,
    ALTER COLUMN service_id  TYPE BIGINT,
    ALTER COLUMN client_id   TYPE BIGINT;

ALTER TABLE appointments ADD CONSTRAINT no_overlap_booking
    EXCLUDE USING gist (
        staff_id WITH =,
        appointment_date WITH =,
        tsrange(appointment_date + start_time, appointment_date + end_time, '[)') WITH &&
    )
    WHERE (status <> 'CANCELLED'
           AND start_time IS NOT NULL AND end_time IS NOT NULL
           AND staff_id IS NOT NULL);

-- ── 4. foreign keys ────────────────────────────────────────────────────────
-- NOT VALID: enforced for every INSERT/UPDATE from now on; the one-off scan of
-- existing rows is deferred (a later `ALTER TABLE ... VALIDATE CONSTRAINT` off-peak).
-- ON DELETE SET NULL everywhere: an appointment is a historical record and keeps
-- its snapshot columns (service_name / client_name / price) when a referenced
-- business / staff / service / client is removed.
ALTER TABLE appointments
    ADD CONSTRAINT fk_appointments_business FOREIGN KEY (business_id)
        REFERENCES businesses (id) ON DELETE SET NULL NOT VALID,
    ADD CONSTRAINT fk_appointments_staff FOREIGN KEY (staff_id)
        REFERENCES staff (id) ON DELETE SET NULL NOT VALID,
    ADD CONSTRAINT fk_appointments_service FOREIGN KEY (service_id)
        REFERENCES services (id) ON DELETE SET NULL NOT VALID,
    ADD CONSTRAINT fk_appointments_client FOREIGN KEY (client_id)
        REFERENCES clients (id) ON DELETE SET NULL NOT VALID;

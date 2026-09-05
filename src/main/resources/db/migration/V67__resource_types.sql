-- #282: no Room/Resource/Equipment concept existed anywhere — a business needing a
-- shared physical resource (a treatment room, a tanning bed) had no way to model that
-- constraint, so the system could double-book a resource only one staff+resource pair
-- can use at a time.
--
-- Product decision (v1 scope): a resource TYPE is a named pool with a quantity (e.g.
-- "Treatment Room" x2 means up to 2 concurrent bookings needing it are fine, a 3rd
-- conflicts) — not individually distinct/named resources. A service optionally
-- requires one resource type; the system auto-checks/reserves capacity at booking
-- time rather than the client picking a specific resource.
CREATE TABLE resource_types (
    id BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL,
    name VARCHAR(255) NOT NULL,
    quantity INTEGER NOT NULL DEFAULT 1,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT now()
);

CREATE INDEX idx_resource_types_business_id ON resource_types (business_id);

-- Which resource type (if any) a service requires.
ALTER TABLE services ADD COLUMN resource_type_id BIGINT;

-- Snapshot of which resource type an appointment reserved, so cancelling it correctly
-- frees capacity (the same "status <> CANCELLED" convention used for staff conflicts).
ALTER TABLE appointments ADD COLUMN resource_type_id BIGINT;
CREATE INDEX idx_appointments_resource_type_id ON appointments (resource_type_id) WHERE resource_type_id IS NOT NULL;
